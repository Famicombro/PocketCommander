package com.famicombro.pocketcommander.ui

import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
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
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collect
import com.famicombro.pocketcommander.input.DIRECTION_REPEAT_INTERVAL_MS
import kotlin.math.abs

internal val LocalPocketRepeatDirection = staticCompositionLocalOf<() -> Int> { { 0 } }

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
        edge?.let { anchor ->
            if (target() != index) return false
            val layout = list.layoutInfo
            val row = layout.visibleItemsInfo.firstOrNull { it.index == index && (key == null || it.key == key) }
                ?: return false
            val height = rowHeights[row.key] ?: row.size
            val bottom = row.offset + row.size
            return height == anchor.height && if (anchor.direction > 0) bottom == layout.viewportEndOffset
                else bottom - height == layout.viewportStartOffset
        }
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

    suspend fun follow(automatic: () -> Boolean, speed: Float, repeatDirection: () -> Int) {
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
                else {
                    glide(automatic, speed, repeatDirection)
                    val latest = target()
                    val currentLayout = list.layoutInfo
                    if (automatic() && latest != null && latest in 0 until currentLayout.totalItemsCount &&
                        currentLayout.visibleItemsInfo.isNotEmpty() && currentLayout.offsetTo(latest) == null
                    ) jump(latest, currentLayout)
                }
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

    private suspend fun glide(automatic: () -> Boolean, speed: Float, repeatDirection: () -> Int) {
        list.scroll {
            val pace = CursorScrollPace(speed)
            while (automatic()) {
                val frame = withFrameNanos { it }
                val elapsed = pace.elapsed(frame)
                if (!automatic()) break
                val index = target() ?: break
                val layout = list.layoutInfo
                val offset = layout.offsetTo(index) ?: break
                val repeat = repeatDirection()
                if (offset == 0) {
                    lastPlaced = index
                    val anchor = edge ?: break
                    val canContinue = if (anchor.direction > 0) list.canScrollForward else list.canScrollBackward
                    if (repeat != anchor.direction || !canContinue) break
                    // Keep the scroll mutation and edge highlight while waiting for the next logical row.
                    continue
                }
                val direction = if (offset > 0) 1 else -1
                if (direction > 0 && !list.canScrollForward || direction < 0 && !list.canScrollBackward) break
                val row = layout.visibleItemsInfo.firstOrNull { it.index == index }
                    ?: if (direction > 0) layout.visibleItemsInfo.last() else layout.visibleItemsInfo.first()
                val height = rowHeights[row.key] ?: row.size
                if (edge?.direction != direction || edge?.height != height) edge = EdgeHighlight(direction, height)
                scrollBy(pace.displacement(index, offset, repeat, elapsed))
            }
        }
    }
}

internal class CursorScrollPace(private val speed: Float) {
    private var previousFrame: Long? = null
    private var previousTarget: Int? = null
    private var previousDirection = 0
    private var velocity = speed

    fun elapsed(frame: Long): Float {
        val duration = previousFrame?.let { (frame - it) / 1_000_000_000f } ?: (1f / 120)
        previousFrame = frame
        return duration.coerceIn(0f, 1f / 45)
    }

    fun displacement(index: Int, offset: Int, repeat: Int, elapsed: Float): Float {
        val direction = offset.compareTo(0)
        if (direction == 0) return 0f
        val followingRepeat = repeat == direction
        if (index != previousTarget || direction != previousDirection) {
            velocity = (abs(offset.toFloat()) * 1_000f / DIRECTION_REPEAT_INTERVAL_MS).coerceAtMost(speed)
            previousTarget = index
            previousDirection = direction
        }
        val step = (if (followingRepeat) velocity else speed) * elapsed
        return offset.toFloat().coerceIn(-step, step)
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
internal fun Modifier.pocketEdge(cursor: PocketListCursor, color: Color): Modifier {
    val action by rememberUpdatedState(LocalPocketCursorAction.current)
    val appearance = LocalPanelAppearance.current
    return drawBehind {
        clipRect {
            cursor.motion.draw(this, cursor.placement(), action(), color, appearance.value.cursorRadius)
        }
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
    val repeatDirection by rememberUpdatedState(LocalPocketRepeatDirection.current)
    val speed = with(LocalDensity.current) { PocketMotion.ScrollDpPerSecond.dp.toPx() }
    val cursor = remember(list, firstRow) { PocketListCursor(list, firstRow) { target } }
    val action by rememberUpdatedState(LocalPocketCursorAction.current)
    LaunchedEffect(cursor) { cursor.motion.follow(cursor::placement) { action() } }
    LaunchedEffect(cursor, speed) { cursor.follow({ follow }, speed) { repeatDirection() } }
    return cursor
}
