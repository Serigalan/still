package com.kongeskog.still.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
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

/** Turns [list] a screen on, or back, keeping [overlap] of the last one in view. */
private suspend fun turn(list: LazyListState, reversed: Boolean, forward: Boolean, overlap: Float) {
    val info = list.layoutInfo
    val viewport = (info.viewportEndOffset - info.viewportStartOffset).toFloat()
    val step = (viewport - overlap).coerceAtLeast(viewport / 2)
    list.scrollBy(if (forward != reversed) step else -step)
}

private suspend fun turn(scroll: ScrollState, forward: Boolean, overlap: Float) {
    val viewport = scroll.viewportSize.toFloat()
    val step = (viewport - overlap).coerceAtLeast(viewport / 2)
    scroll.scrollBy(if (forward) step else -step)
}

/**
 * Pages [list] by a screen at a time, without animation: on e-ink a jump is one clean redraw.
 * [reversed] for a list laid out from the bottom, such as a conversation.
 */
@Composable
fun PagedByKeys(list: LazyListState, reversed: Boolean = false) {
    val overlap = with(LocalDensity.current) { Overlap.toPx() }
    PagedByKeys { forward -> turn(list, reversed, forward, overlap) }
}

/** Pages a scrolling column by a screen at a time, without animation. */
@Composable
fun PagedByKeys(scroll: ScrollState) {
    val overlap = with(LocalDensity.current) { Overlap.toPx() }
    PagedByKeys { forward -> turn(scroll, forward, overlap) }
}

/** How far a finger has to travel for a swipe to turn the page. */
private val SwipeDistance = 24.dp

/**
 * A swipe up or down turns the page once the finger lifts, a screen at a time as the volume keys
 * do, instead of the content following the finger: on e-ink every step of a scroll is a redraw
 * that leaves ghosts. Taps and long presses still reach what is under the finger, and the list
 * keeps its scroll actions for accessibility services.
 */
fun Modifier.pagedSwipe(list: LazyListState, reversed: Boolean = false): Modifier = composed {
    val overlap = with(LocalDensity.current) { Overlap.toPx() }
    swipeToTurn { forward -> turn(list, reversed, forward, overlap) }
}

/** A column that turns a screen at a time when swiped, in place of `verticalScroll`. */
fun Modifier.pagedScroll(scroll: ScrollState): Modifier = composed {
    val overlap = with(LocalDensity.current) { Overlap.toPx() }
    swipeToTurn { forward -> turn(scroll, forward, overlap) }.verticalScroll(scroll)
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
