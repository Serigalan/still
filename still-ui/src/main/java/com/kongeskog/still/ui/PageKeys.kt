package com.kongeskog.still.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.abs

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
 * Turns [list] a page on or back. A list read from the top turns whole items: the next page
 * starts with the first item that did not fit, even when it is the last one (the list needs
 * [pageRoom] below its items for that). A conversation, laid out from the bottom, turns a
 * screen keeping [overlap] of the last one in view.
 */
private suspend fun turn(list: LazyListState, reversed: Boolean, forward: Boolean, overlap: Float) {
    val info = list.layoutInfo
    val viewport = (info.viewportEndOffset - info.viewportStartOffset).toFloat()
    if (reversed) {
        val step = (viewport - overlap).coerceAtLeast(viewport / 2)
        list.scrollBy(if (forward != reversed) step else -step)
        return
    }
    if (forward) {
        // Offsets count from the top of the visible area.
        val next = info.visibleItemsInfo.firstOrNull { it.offset + it.size > info.viewportEndOffset } ?: return
        if (next.offset <= 0) list.scrollBy(viewport) else list.scrollToItem(next.index)
    } else {
        if (list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset == 0) return
        list.scrollBy(-viewport)
        // Back a screen, then down to the first item that is whole, so the page starts with one.
        val top = list.layoutInfo.visibleItemsInfo.firstOrNull { it.offset >= 0 }
        if (list.firstVisibleItemScrollOffset != 0 && top != null && top.size < viewport) list.scrollToItem(top.index)
    }
}

/** Room below a paged list's items, so that its last page can start at the top as the others do. */
@Composable
fun pageRoom(): PaddingValues = PaddingValues(bottom = LocalConfiguration.current.screenHeightDp.dp)

/**
 * Pages [list] by a screen at a time, without animation: on e-ink a jump is one clean redraw.
 * [reversed] for a list laid out from the bottom, such as a conversation.
 */
@Composable
fun PagedByKeys(list: LazyListState, reversed: Boolean = false, onTurn: () -> Unit = {}) {
    val overlap = with(LocalDensity.current) { Overlap.toPx() }
    val turned = rememberUpdatedState(onTurn)
    PagedByKeys { forward -> turned.value(); turn(list, reversed, forward, overlap) }
}

/** How far a finger has to travel for a swipe to turn the page. */
private val SwipeDistance = 24.dp

/**
 * A swipe up or down turns the page once the finger lifts, a screen at a time as the volume keys
 * do, instead of the content following the finger: on e-ink every step of a scroll is a redraw
 * that leaves ghosts. Taps and long presses still reach what is under the finger, and the list
 * keeps its scroll actions for accessibility services.
 */
fun Modifier.pagedSwipe(list: LazyListState, reversed: Boolean = false, onTurn: () -> Unit = {}): Modifier = composed {
    val overlap = with(LocalDensity.current) { Overlap.toPx() }
    val turned = rememberUpdatedState(onTurn)
    val swiped = swipeToTurn { forward -> turned.value(); turn(list, reversed, forward, overlap) }
    if (reversed) {
        swiped
    } else {
        // An item cut off at the bottom is not shown: it starts the next page.
        swiped.drawWithContent {
            val info = list.layoutInfo
            val items = info.visibleItemsInfo
            val cut = items.lastOrNull()?.let { it.offset + it.size > info.viewportEndOffset } == true
            val whole = items.lastOrNull { it.offset + it.size <= info.viewportEndOffset }
            if (cut && whole != null) {
                clipRect(bottom = (whole.offset + whole.size - info.viewportStartOffset).toFloat()) { this@drawWithContent.drawContent() }
            } else {
                drawContent()
            }
        }
    }
}

/**
 * A column shown a page at a time, as Messages' settings are: every page starts with a whole
 * child, a child cut off at the bottom is hidden until the next page, and the last child gets
 * a page of its own if that is where it falls. Swipes and, with [keys], the volume keys turn
 * the pages. The column still scrolls for accessibility services; while it stands between
 * pages, only what fits whole is shown.
 */
@Composable
fun PagedColumn(
    modifier: Modifier = Modifier,
    scroll: ScrollState = rememberScrollState(),
    padding: PaddingValues = PaddingValues(0.dp),
    spacing: Dp = 0.dp,
    horizontalAlignment: Alignment.Horizontal = Alignment.Start,
    keys: Boolean = true,
    content: @Composable () -> Unit,
) {
    val pages = remember { ColumnPages() }
    if (keys) PagedByKeys { forward -> pages.turn(scroll, forward) }
    BoxWithConstraints(modifier) {
        val viewport = if (constraints.hasBoundedHeight) constraints.maxHeight else Int.MAX_VALUE
        Layout(
            content,
            Modifier
                .fillMaxWidth()
                .swipeToTurn { forward -> pages.turn(scroll, forward) }
                .verticalScroll(scroll)
                .drawWithContent {
                    clipRect(bottom = pages.endOf(scroll.value).toFloat()) { this@drawWithContent.drawContent() }
                },
        ) { measurables, outer ->
            val start = padding.calculateLeftPadding(layoutDirection).roundToPx()
            val end = padding.calculateRightPadding(layoutDirection).roundToPx()
            val top = padding.calculateTopPadding().roundToPx()
            val bottom = padding.calculateBottomPadding().roundToPx()
            val gap = spacing.roundToPx()
            val child = Constraints(maxWidth = (outer.maxWidth - start - end).coerceAtLeast(0))
            val placeables = measurables.map { it.measure(child) }
            val tops = IntArray(placeables.size)
            var y = top
            placeables.forEachIndexed { i, p ->
                if (i > 0) y += gap
                tops[i] = y
                y += p.height
            }
            val contentHeight = y + bottom
            pages.layout(tops, IntArray(placeables.size) { tops[it] + placeables[it].height }, viewport)
            val height = if (pages.starts.size > 1) maxOf(contentHeight, pages.starts.last() + viewport) else contentHeight
            layout(outer.maxWidth, height) {
                val room = outer.maxWidth - start - end
                placeables.forEachIndexed { i, p -> p.place(start + horizontalAlignment.align(p.width, room, layoutDirection), tops[i]) }
            }
        }
    }
}

/** Where the pages of a [PagedColumn] start, in pixels from its top. */
private class ColumnPages {
    var starts: List<Int> = listOf(0)
        private set
    private var viewport = Int.MAX_VALUE

    fun layout(tops: IntArray, bottoms: IntArray, viewport: Int) {
        this.viewport = viewport
        val found = arrayListOf(0)
        if (viewport != Int.MAX_VALUE && viewport > 0) {
            var s = 0
            while (true) {
                // The first child that does not fit whole starts the next page.
                val i = tops.indices.firstOrNull { bottoms[it] > tops[it] && bottoms[it] > s + viewport } ?: break
                val next = if (tops[i] > s) tops[i] else s + viewport
                found += next
                s = next
            }
        }
        starts = found
    }

    /** The bottom of what is shown when the column stands at [at]: the start of the next page. */
    fun endOf(at: Int): Int {
        if (viewport == Int.MAX_VALUE) return Int.MAX_VALUE
        val next = starts.firstOrNull { it > at }
        return if (next != null && next <= at + viewport) next else at + viewport
    }

    suspend fun turn(scroll: ScrollState, forward: Boolean) {
        val at = scroll.value
        val target = if (forward) starts.firstOrNull { it > at } else starts.lastOrNull { it < at }
        if (target != null) scroll.scrollTo(target)
    }
}

/**
 * Takes a vertical drag before the scrolling content under it sees it: past the touch slop every
 * move is consumed on the way down, so the list never starts to scroll and a tap under the finger
 * is cancelled, as when scrolling. Horizontal drags, as on a slider, are left alone.
 */
@Composable
internal fun Modifier.swipeToTurn(onPage: suspend (forward: Boolean) -> Unit): Modifier {
    val scope = rememberCoroutineScope()
    val current = rememberUpdatedState(onPage)
    val distance = with(LocalDensity.current) { SwipeDistance.toPx() }
    return pointerInput(Unit) {
        val slop = viewConfiguration.touchSlop
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            var along = 0f
            var across = 0f
            var dragging = false
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (!change.pressed) {
                    if (dragging) {
                        change.consume()
                        // Up the screen is on: the finger pushes the page away, as on paper.
                        if (abs(along) >= distance) {
                            val forward = along < 0
                            scope.launch { current.value(forward) }
                        }
                    }
                    break
                }
                val moved = change.positionChange()
                along += moved.y
                across += moved.x
                if (!dragging && abs(along) > slop && abs(along) > abs(across)) dragging = true
                if (!dragging && abs(across) > slop) break
                if (dragging) event.changes.forEach { it.consume() }
            }
        }
    }
}
