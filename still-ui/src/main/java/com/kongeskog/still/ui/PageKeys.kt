package com.kongeskog.still.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** Which volume key turns the page forward, if either does. */
enum class PageKeysMode { Off, DownForward, UpForward }

/**
 * Lets the volume keys page through what is on screen, as reading apps on the Kompakt do. A screen
 * with something to page through registers it while it is shown; the latest registration is the
 * screen on top. Used from the main thread only.
 */
object PageKeys {
    private val pagers = ArrayList<(Boolean) -> Unit>()

    /** True when the screen on top can be paged. */
    val active: Boolean get() = pagers.isNotEmpty()

    /** Turns the page on the screen on top: forward is down the screen. */
    fun page(forward: Boolean) {
        pagers.lastOrNull()?.invoke(forward)
    }

    internal fun add(pager: (Boolean) -> Unit) = pagers.add(pager)
    internal fun remove(pager: (Boolean) -> Unit) = pagers.remove(pager)
}

/** What overlaps between one page and the next, so the eye keeps its place. */
private val Overlap = 48.dp

/** Registers [onPage] for the volume keys while this is composed. */
@Composable
fun PagedByKeys(onPage: suspend (forward: Boolean) -> Unit) {
    val scope = rememberCoroutineScope()
    val current = rememberUpdatedState(onPage)
    DisposableEffect(Unit) {
        val pager: (Boolean) -> Unit = { forward -> scope.launch { current.value(forward) } }
        PageKeys.add(pager)
        onDispose { PageKeys.remove(pager) }
    }
}

/**
 * Pages [list] by a screen at a time, without animation: on e-ink a jump is one clean redraw.
 * [reversed] for a list laid out from the bottom, such as a conversation.
 */
@Composable
fun PagedByKeys(list: LazyListState, reversed: Boolean = false) {
    val overlap = with(LocalDensity.current) { Overlap.toPx() }
    PagedByKeys { forward ->
        val info = list.layoutInfo
        val viewport = (info.viewportEndOffset - info.viewportStartOffset).toFloat()
        val step = (viewport - overlap).coerceAtLeast(viewport / 2)
        list.scrollBy(if (forward != reversed) step else -step)
    }
}

/** Pages a scrolling column by a screen at a time, without animation. */
@Composable
fun PagedByKeys(scroll: ScrollState) {
    val overlap = with(LocalDensity.current) { Overlap.toPx() }
    PagedByKeys { forward ->
        val viewport = scroll.viewportSize.toFloat()
        val step = (viewport - overlap).coerceAtLeast(viewport / 2)
        scroll.scrollBy(if (forward) step else -step)
    }
}
