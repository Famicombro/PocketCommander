package com.famicombro.pocketcommander.ui

import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collect

internal val LocalPocketRepeatDeadline = staticCompositionLocalOf<() -> Long?> { { null } }

private data class EdgeHighlight(val direction: Int, val height: Int)

internal class PocketListCursor(private val list: LazyListState, private val firstRow: Int, private val target: () -> Int?) {
    private var lastPlaced by mutableStateOf<Int?>(null)
    private var edge by mutableStateOf<EdgeHighlight?>(null)

    private val shown = derivedStateOf {
        val requested = target() ?: return@derivedStateOf null
        if (edge != null) return@derivedStateOf null
        val layout = list.layoutInfo
        fun isVisible(row: Int?) = layout.visibleItemsInfo.any { it.index == row && layout.intersects(it.offset, it.size) }
        cursorHighlight(requested, lastPlaced, layout.offsetTo(requested) == 0,
            previousVisible = isVisible(lastPlaced)).takeIf(::isVisible)
    }

    val presentedIndex: Int? get() = shown.value
    private val shownKey = derivedStateOf {
        shown.value?.let { index -> list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }?.key }
    }
    val presentedKey: Any? get() = shownKey.value

    fun accepts(index: Int, key: Any? = null): Boolean = presentedIndex == index &&
        (key == null || presentedKey == key)

    fun canActivate(index: Int, key: Any? = null): Boolean {
        if (edge != null) return false
        if (accepts(index, key)) return true
        if (list.isScrollInProgress) return false
        val layout = list.layoutInfo
        val row = layout.visibleItemsInfo.firstOrNull { it.index == index && (key == null || it.key == key) }
            ?: return false
        return cursorScrollAdjustment(row.offset, row.size, layout.viewportStartOffset, layout.viewportEndOffset) == 0
    }

    fun canActivateKey(key: String): Boolean {
        val row = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key } ?: return false
        return canActivate(row.index, key)
    }

    internal val motion = PocketCursorMotion()
    private val rowHeights = mutableStateMapOf<Any, Int>()

    fun setHighlightHeight(key: Any, pixels: Int) { rowHeights[key] = pixels }
    fun clearHighlightHeight(key: Any) { rowHeights.remove(key) }

    fun rowVisible(row: androidx.compose.foundation.lazy.LazyListItemInfo): Boolean {
        val height = rowHeights[row.key] ?: return true
        return list.layoutInfo.intersects(row.offset + row.size - height, height)
    }

    private val highlightPlacement = derivedStateOf { calculatePlacement() }
    fun placement(): CursorPlacement? = highlightPlacement.value

    private fun calculatePlacement(): CursorPlacement? {
        val layout = list.layoutInfo
        val width = layout.viewportSize.width.toFloat()
        val anchor = edge
        if (anchor != null) {
            val viewportHeight = layout.viewportSize.height.toFloat()
            val height = anchor.height.toFloat().coerceIn(0f, viewportHeight)
            val top = if (anchor.direction > 0) viewportHeight - height else 0f
            return CursorPlacement(-1, layout.totalItemsCount, Rect(0f, top, width, top + height), slides = false)
        }
        val index = presentedIndex ?: return null
        val row = layout.visibleItemsInfo.firstOrNull { it.index == index } ?: return null
        val bottom = (row.offset + row.size - layout.viewportStartOffset).toFloat()
        val top = bottom - (rowHeights[row.key] ?: row.size)
        return CursorPlacement(index - firstRow, layout.totalItemsCount - firstRow, Rect(0f, top, width, bottom),
            slides = !list.isScrollInProgress && target() == index && layout.offsetTo(index) == 0)
    }

    suspend fun follow(automatic: () -> Boolean, speed: Float, repeatDeadline: () -> Long?) {
        snapshotFlow {
            if (!automatic()) return@snapshotFlow null
            val index = target() ?: return@snapshotFlow null
            val layout = list.layoutInfo
            index.takeIf { layout.totalItemsCount > 0 && layout.visibleItemsInfo.isNotEmpty() }
        }.collect { initial ->
            if (initial == null) return@collect
            val layout = list.layoutInfo
            if (initial !in 0 until layout.totalItemsCount) return@collect
            val offset = layout.offsetTo(initial)
            if (offset == 0) {
                lastPlaced = initial
                return@collect
            }
            try {
                if (offset == null || !android.animation.ValueAnimator.areAnimatorsEnabled()) jump(initial, layout)
                else glide(automatic, speed, repeatDeadline)
            } catch (_: CancellationException) {
                currentCoroutineContext().ensureActive()
            } finally {
                edge = null
            }
        }
    }

    private suspend fun jump(index: Int, layout: LazyListLayoutInfo) {
        val above = index < list.firstVisibleItemIndex
        if (layout.visibleItemsInfo.none { it.index == index }) {
            list.scrollToItem(index, cursorArrivalOffset(above,
                layout.viewportEndOffset - layout.viewportStartOffset, layout.visibleItemsInfo.last().size))
        }
        val displacement = list.layoutInfo.offsetTo(index) ?: 0
        if (displacement != 0) list.scroll { scrollBy(displacement.toFloat()) }
        if (list.layoutInfo.offsetTo(index) == 0) lastPlaced = index
    }

    private suspend fun glide(automatic: () -> Boolean, speed: Float, repeatDeadline: () -> Long?) {
        list.scroll {
            var previousFrame = 0L
            while (automatic()) {
                val index = target() ?: break
                val layout = list.layoutInfo
                val offset = layout.offsetTo(index) ?: break
                if (offset == 0) {
                    lastPlaced = index
                    break
                }
                val direction = if (offset > 0) 1 else -1
                val row = layout.visibleItemsInfo.firstOrNull { it.index == index }
                    ?: if (direction > 0) layout.visibleItemsInfo.last() else layout.visibleItemsInfo.first()
                if (edge?.direction != direction) edge = EdgeHighlight(direction, rowHeights[row.key] ?: row.size)
                val frame = withFrameNanos { it }
                // A new target can be published while waiting for the frame.
                if (target() != index || !automatic()) continue
                val elapsed = if (previousFrame == 0L) 1f / 120 else
                    ((frame - previousFrame) / 1_000_000_000f).coerceIn(0f, 1f / 45)
                previousFrame = frame
                // During repeat, spread the remaining pixels over the time until the next input step.
                val deadline = repeatDeadline()
                val distance = if (deadline == null) speed * elapsed else {
                    val remaining = ((deadline - SystemClock.uptimeMillis()) / 1000f).coerceAtLeast(elapsed)
                    kotlin.math.abs(offset) * elapsed / remaining
                }
                val limit = distance.coerceAtLeast(1f)
                if (scrollBy(offset.toFloat().coerceIn(-limit, limit)) == 0f) break
            }
        }
    }
}

@Composable
internal fun ReportPocketListCursor(cursor: PocketListCursor, report: (PocketListCursor?) -> Unit) {
    val currentReport by rememberUpdatedState(report)
    DisposableEffect(cursor) {
        currentReport(cursor)
        onDispose { currentReport(null) }
    }
}

@Composable
internal fun Modifier.pocketEdge(cursor: PocketListCursor, color: Color, radius: androidx.compose.ui.unit.Dp = 0.dp): Modifier {
    val action by rememberUpdatedState(LocalPocketCursorAction.current)
    return drawBehind {
        val placement = cursor.placement()
        cursor.motion.draw(this, placement, action(), color, if (placement?.index == -1) 0.dp else radius)
    }
}

private fun LazyListLayoutInfo.intersects(offset: Int, size: Int) =
    offset < viewportEndOffset && offset + size > viewportStartOffset

private fun LazyListLayoutInfo.offsetTo(index: Int): Int? {
    val row = visibleItemsInfo.firstOrNull { it.index == index }
    if (row != null) return cursorScrollAdjustment(row.offset, row.size, viewportStartOffset, viewportEndOffset)
    val edge = (if (index < (visibleItemsInfo.firstOrNull()?.index ?: return null))
        visibleItemsInfo.firstOrNull() else visibleItemsInfo.lastOrNull()) ?: return null
    return adjacentCursorOffset(index, edge.index, edge.offset, edge.size, mainAxisItemSpacing,
        viewportStartOffset, viewportEndOffset)
}

@Composable
internal fun rememberPocketListCursor(
    list: LazyListState, index: Int?, automatic: Boolean = true, firstRow: Int = 0
): PocketListCursor {
    val target by rememberUpdatedState(index)
    val follow by rememberUpdatedState(automatic)
    val repeatDeadline by rememberUpdatedState(LocalPocketRepeatDeadline.current)
    val speed = with(LocalDensity.current) { PocketMotion.ScrollDpPerSecond.dp.toPx() }
    val cursor = remember(list, firstRow) { PocketListCursor(list, firstRow) { target } }
    val action by rememberUpdatedState(LocalPocketCursorAction.current)
    LaunchedEffect(cursor) { cursor.motion.follow(cursor::placement) { action() } }
    LaunchedEffect(cursor, speed) { cursor.follow({ follow }, speed) { repeatDeadline() } }
    return cursor
}
