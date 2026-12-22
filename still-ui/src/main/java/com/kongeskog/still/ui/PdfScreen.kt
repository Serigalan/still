package com.kongeskog.still.ui

import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import com.serigalan.kompakt.kit.Rule
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The pages of one PDF, drawn by Android's own renderer. It opens one page at a time and is not
 * safe across threads, so every use holds the lock.
 */
private class PdfPages private constructor(private val fd: ParcelFileDescriptor, private val renderer: PdfRenderer) {
    /** Width over height of every page, read once so the list keeps its layout while scrolling. */
    val ratios: List<Float> = List(renderer.pageCount) { i ->
        renderer.openPage(i).use { if (it.width > 0 && it.height > 0) it.width.toFloat() / it.height else 1f }
    }
    private var closed = false

    /** One page as a picture [width] pixels wide, on white, or null once closed. */
    fun render(index: Int, width: Int): ImageBitmap? = synchronized(this) {
        if (closed) return null
        renderer.openPage(index).use { page ->
            val height = (width / ratios[index]).toInt().coerceIn(1, width * 4)
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(android.graphics.Color.WHITE)
            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            bitmap.asImageBitmap()
        }
    }

    fun close() = synchronized(this) {
        if (!closed) {
            closed = true
            renderer.close()
            fd.close()
        }
    }

    companion object {
        /** Null for anything the renderer cannot show, such as a PDF with a password. */
        fun open(file: File): PdfPages? {
            val fd = try {
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            } catch (_: Exception) {
                return null
            }
            var renderer: PdfRenderer? = null
            return try {
                renderer = PdfRenderer(fd)
                PdfPages(fd, renderer).takeIf { it.ratios.isNotEmpty() } ?: throw IllegalStateException("no pages")
            } catch (_: Exception) {
                runCatching { renderer?.close() }
                runCatching { fd.close() }
                null
            }
        }
    }
}

/**
 * A PDF shown like pictures: page under page at the screen's width, drawn only as it scrolls into
 * view. The line below the title says which page is in view. Null [file] while it is being
 * prepared; [onCannotShow] when the renderer cannot open it.
 */
@Composable
fun PdfScreen(title: String, file: File?, onBack: () -> Unit, onCannotShow: () -> Unit) {
    val pages by produceState<PdfPages?>(null, file) {
        if (file == null) return@produceState
        val opened = withContext(Dispatchers.IO) { PdfPages.open(file) }
        if (opened == null) {
            onCannotShow()
            return@produceState
        }
        value = opened
        awaitDispose { opened.close() }
    }
    val list = rememberLazyListState()
    val current by remember {
        derivedStateOf {
            // The page that fills most of the screen.
            val info = list.layoutInfo
            info.visibleItemsInfo.maxByOrNull { item ->
                minOf(item.offset + item.size, info.viewportEndOffset) - maxOf(item.offset, info.viewportStartOffset)
            }?.index ?: 0
        }
    }
    // A page at a time: a page taller than the screen is first shown to its end.
    val overlap = with(LocalDensity.current) { Overlap.toPx() }
    val turn: suspend (Boolean) -> Unit = turn@{ forward ->
        val info = list.layoutInfo
        val start = info.viewportStartOffset
        val end = info.viewportEndOffset
        val shown = info.visibleItemsInfo.firstOrNull { it.index == current } ?: return@turn
        val step = (end - start - overlap).coerceAtLeast((end - start) / 2f)
        if (forward) {
            val hidden = shown.offset + shown.size - end
            if (hidden > 1) list.scrollBy(minOf(step, hidden.toFloat()))
            else if (current + 1 < info.totalItemsCount) list.scrollToItem(current + 1)
        } else {
            val hidden = start - shown.offset
            if (hidden > 1) list.scrollBy(-minOf(step, hidden.toFloat()))
            else if (current > 0) list.scrollToItem(current - 1)
        }
    }
    val doc = pages
    val label = doc?.let { stringResource(R.string.page_of, current + 1, it.ratios.size) }
    Screen(title, onBack, label = label) {
        if (doc == null) return@Screen
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val width = with(LocalDensity.current) { maxWidth.roundToPx() }
            // Room below the last page, so that it can start at the top as the others do.
            LazyColumn(Modifier.fillMaxSize().turnedBy(turn), state = list, contentPadding = PaddingValues(bottom = maxHeight)) {
                items(doc.ratios.size) { i ->
                    val image by produceState<ImageBitmap?>(null, doc, i, width) {
                        value = withContext(Dispatchers.IO) { doc.render(i, width) }
                    }
                    Box(Modifier.fillMaxWidth().aspectRatio(doc.ratios[i].coerceAtLeast(0.25f))) {
                        image?.let { Image(it, stringResource(R.string.page_of, i + 1, doc.ratios.size), Modifier.fillMaxSize()) }
                    }
                    if (i < doc.ratios.lastIndex) Rule()
                }
            }
        }
    }
}
