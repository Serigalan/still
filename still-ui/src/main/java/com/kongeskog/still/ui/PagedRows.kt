package com.kongeskog.still.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mudita.mmd.R as MmdR

/** Width of the page bar beside a paged list: narrower than in Messages, to leave the rows more room. */
private val PageBarWidth = 40.dp

/**
 * A list shown a page at a time, like the conversation list in Messages: every page holds as
 * many whole rows of [rowHeight] as fit, the last page only what is left, and nothing is shown
 * twice. A swipe, the volume keys or the arrows of the bar on the right turn the page; a long
 * press on an arrow goes to the first or last page, and a tap on the track to the page there.
 * The bar is only there when there is more than one page.
 */
@Composable
fun PagedRows(
    count: Int,
    rowHeight: Dp,
    modifier: Modifier = Modifier,
    key: (Int) -> Any,
    /** Draws row `index`; `besideBar` is true when the page bar follows, so the row can run up to it. */
    row: @Composable (index: Int, besideBar: Boolean) -> Unit,
) {
    BoxWithConstraints(modifier) {
        val perPage = (maxHeight / rowHeight).toInt().coerceAtLeast(1)
        val pages = ((count + perPage - 1) / perPage).coerceAtLeast(1)
        var chosen by rememberSaveable { mutableIntStateOf(0) }
        val page = chosen.coerceIn(0, pages - 1)
        val go = rememberUpdatedState { target: Int -> chosen = target.coerceIn(0, pages - 1) }
        val list = rememberLazyListState()
        LaunchedEffect(page, perPage) { list.scrollToItem(page * perPage) }
        val bar = pages > 1
        PagedByKeys { forward -> go.value(page + if (forward) 1 else -1) }
        Row(Modifier.fillMaxSize()) {
            LazyColumn(
                Modifier
                    .weight(1f)
                    .height(rowHeight * perPage)
                    .swipeToTurn { forward -> go.value(page + if (forward) 1 else -1) },
                state = list,
            ) {
                // Empty rows fill the last page, so it starts with its own first row.
                items(pages * perPage, key = { if (it < count) key(it) else "blank-$it" }) { i ->
                    Box(Modifier.fillMaxWidth().height(rowHeight)) { if (i < count) row(i, bar) }
                }
            }
            if (bar) PageBar(page, pages, go.value)
        }
    }
}

/** The bar of Messages' paged lists: an arrow up, the track with the current page, an arrow down. */
@Composable
private fun PageBar(page: Int, pages: Int, onPage: (Int) -> Unit) {
    Column(Modifier.width(PageBarWidth).fillMaxHeight().padding(bottom = 2.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        PageArrow(up = true, enabled = page > 0, onClick = { onPage(page - 1) }, onLongClick = { onPage(0) })
        Canvas(
            Modifier
                .weight(1f)
                .width(6.dp)
                .pointerInput(pages) {
                    detectTapGestures { at -> onPage((at.y / size.height * pages).toInt()) }
                },
        ) {
            val stroke = 1.dp.toPx()
            val radius = CornerRadius(8.dp.toPx())
            drawRoundRect(
                Color.Black, Offset(stroke / 2, stroke / 2), Size(size.width - stroke, size.height - stroke),
                radius, style = Stroke(stroke),
            )
            val step = size.height / pages
            drawRoundRect(Color.Black, Offset(0f, step * page), Size(size.width, step), radius)
        }
        PageArrow(up = false, enabled = page < pages - 1, onClick = { onPage(page + 1) }, onLongClick = { onPage(pages - 1) })
    }
}

/** Filled when there is a page that way, dotted when there is none. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PageArrow(up: Boolean, enabled: Boolean, onClick: () -> Unit, onLongClick: () -> Unit) {
    val description = stringResource(if (up) R.string.previous_page else R.string.next_page)
    val icon = when {
        up && enabled -> MmdR.drawable.chevron_filled_up
        up -> MmdR.drawable.chevron_dotted_up
        enabled -> MmdR.drawable.chevron_filled_down
        else -> MmdR.drawable.chevron_dotted_down
    }
    Box(
        Modifier
            .size(width = PageBarWidth, height = 48.dp)
            .semantics { contentDescription = description }
            .combinedClickable(
                enabled = enabled, role = Role.Button, interactionSource = null, indication = null,
                onClick = onClick, onLongClick = onLongClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Image(painterResource(icon), contentDescription = null, modifier = Modifier.size(24.dp))
    }
}
