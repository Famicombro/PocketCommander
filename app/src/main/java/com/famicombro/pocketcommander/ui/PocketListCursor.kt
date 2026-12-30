package com.famicombro.pocketcommander.ui

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween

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
import kotlinx.coroutines.flow.collectLatest
import com.famicombro.pocketcommander.input.DIRECTION_REPEAT_INTERVAL_MS

internal val LocalPocketRepeatDirection = staticCompositionLocalOf<() -> Int> { { 0 } }

internal val LocalPocketPageRepeatDirection = staticCompositionLocalOf<() -> Int> { { 0 } }

private data class EdgeHighlight(val direction: Int, val height: Int)
internal data class PageCursorTarget(val index: Int, val direction: Int)
internal data class PageScrollRequest(val direction: Int, val tapIndex: Int?) {
    fun accepts(target: PageCursorTarget): Boolean =
        target.direction == direction && (tapIndex == null || target.index == tapIndex)
}

internal fun PageCursorTarget.scrollRequest(repeatDirection: Int): PageScrollRequest =
    PageScrollRequest(direction, index.takeUnless { repeatDirection == direction })

internal fun GridRows.cellPlacement(row: Int, item: Int, width: Float, top: Float, bottom: Float,
                                    slides: Boolean): CursorPlacement {
    val column = item - start(row)
    val bounds = Rect(width * column / columns, top, width * (column + 1) / columns, bottom)
    return CursorPlacement(item, count, bounds, slides)
}

internal class PocketListCursor(private val list: LazyListState, private val firstRow: Int,
                               private val grid: GridRows? = null,
                               private val cell: () -> Int, private val target: () -> Int?) {
    private var lastPlaced by mutableStateOf<Int?>(null)
    private var edge by mutableStateOf<EdgeHighlight?>(null)
    private var pageEdge by mutableStateOf<EdgeHighlight?>(null)

    private val shown = derivedStateOf {
        val requested = target() ?: return@derivedStateOf null
        if (edge != null || pageEdge != null) return@derivedStateOf null
        val layout = list.layoutInfo
        fun isVisible(row: Int?) = layout.visibleItemsInfo.any { it.index == row && layout.intersects(it.offset, it.size) }
        if (grid != null) return@derivedStateOf requested.takeIf { index ->
            layout.visibleItemsInfo.any { it.index == index && rowVisible(it) }
        }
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
        if (pageEdge != null) return false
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
        val anchor = pageEdge ?: edge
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
        if (grid != null) {
            val item = cell()
            if (index !in 0 until grid.rows || item !in grid.start(index) until grid.start(index + 1)) return null
            return grid.cellPlacement(index, item, width, top, bottom, !list.isScrollInProgress && layout.offsetTo(index) == 0)
        }
        return CursorPlacement(index - firstRow, layout.totalItemsCount - firstRow, Rect(0f, top, width, bottom),
            slides = !list.isScrollInProgress && target() == index && layout.offsetTo(index) == 0)
    }

    suspend fun follow(automatic: () -> Boolean, speed: Float, repeatDirection: () -> Int) {
        if (grid != null) return followGrid(automatic, speed, repeatDirection)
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

    // A grid draws its cursor on the cell itself, not on a fixed overlay at the edge.
    // Cancel obsolete row requests and never snap a visible cell on key-up.
    private suspend fun followGrid(automatic: () -> Boolean, speed: Float, repeatDirection: () -> Int) {
        snapshotFlow { if (automatic() && list.layoutInfo.visibleItemsInfo.isNotEmpty()) target() else null }
            .collectLatest { index ->
                if (index == null) return@collectLatest
                fun current() = automatic() && target() == index
                val layout = list.layoutInfo
                if (index !in 0 until layout.totalItemsCount || !current()) return@collectLatest
                val distance = layout.offsetTo(index)
                if (distance == 0) return@collectLatest
                if (distance == null || !android.animation.ValueAnimator.areAnimatorsEnabled()) {
                    jump(index, layout, ::current)
                    return@collectLatest
                }
                val held = repeatDirection() != 0
                val pace = CursorScrollPace(speed)
                list.scroll {
                    while (current()) {
                        val elapsed = pace.elapsed(withFrameNanos { it })
                        if (!current()) break
                        val info = list.layoutInfo
                        val repeating = held && repeatDirection() != 0
                        // The first row of a group also contains its heading. Only reveal the cells.
                        val row = if (held && !repeating) info.visibleItemsInfo.firstOrNull { it.index == index } else null
                        val offset = if (row != null) {
                            val height = rowHeights[row.key] ?: row.size
                            cursorScrollAdjustment(row.offset + row.size - height, height,
                                info.viewportStartOffset, info.viewportEndOffset)
                        } else info.offsetTo(index) ?: break
                        val step = gridScrollStep(offset, distance, speed, elapsed, repeating)
                        if (step == 0f || scrollBy(step) == 0f) break
                    }
                }
            }
    }

    private suspend fun jump(index: Int, layout: LazyListLayoutInfo, isCurrent: () -> Boolean = { true }) {
        if (!isCurrent()) return
        val above = index < list.firstVisibleItemIndex
        if (layout.visibleItemsInfo.none { it.index == index }) {
            list.scrollToItem(index, cursorArrivalOffset(above,
                layout.viewportEndOffset - layout.viewportStartOffset, layout.visibleItemsInfo.last().size))
        }
        val displacement = list.layoutInfo.offsetTo(index) ?: 0
        if (displacement != 0 && isCurrent()) list.scroll {
            if (isCurrent()) scrollBy(displacement.toFloat())
        }
        if (isCurrent() && list.layoutInfo.offsetTo(index) == 0) lastPlaced = index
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
                val repeat = repeatDirection()
                if (repeat == 0 && pace.wasRepeating) break
                val offset = layout.offsetTo(index) ?: if (repeat != 0 && edge?.direction == repeat &&
                    (if (repeat > 0) index > (layout.visibleItemsInfo.lastOrNull()?.index ?: Int.MAX_VALUE)
                    else index < (layout.visibleItemsInfo.firstOrNull()?.index ?: Int.MIN_VALUE))
                ) repeat * Int.MAX_VALUE else break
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
                scrollBy(pace.displacement(offset, repeat, elapsed, height))
            }
        }
        val latest = target()
        val layout = list.layoutInfo
        if (automatic() && latest != null && repeatDirection() == 0 &&
            latest in 0 until layout.totalItemsCount && layout.visibleItemsInfo.isNotEmpty()
        ) jump(latest, layout)
    }

    suspend fun followPages(page: () -> PageCursorTarget?, repeatDirection: () -> Int) {
        snapshotFlow {
            page()?.scrollRequest(if (android.animation.ValueAnimator.areAnimatorsEnabled()) repeatDirection() else 0)
        }.collectLatest { key ->
            val request = page()?.takeIf { key?.accepts(it) == true }
            try {
                if (request == null || key == null) return@collectLatest
                val (index, direction) = request
                val layout = list.layoutInfo
                if (index !in 0 until layout.totalItemsCount || layout.visibleItemsInfo.isEmpty()) return@collectLatest
                if (!android.animation.ValueAnimator.areAnimatorsEnabled()) {
                    jump(index, layout) { page() == request }
                    return@collectLatest
                }
                if (key.tapIndex == null) {
                    anchorPage(layout, request)
                    scrollHeldPages(direction, page, repeatDirection)
                    page()?.takeIf { it.direction == direction }?.let {
                        settlePage(it, page)
                        if (page() == it) pageEdge = null
                    }
                    return@collectLatest
                }
                val distance = pageDistance(layout, request)
                if (distance != 0f && (if (distance > 0) list.canScrollForward else list.canScrollBackward)) {
                    anchorPage(layout, request)
                    list.scroll {
                        var previous = 0f
                        animate(0f, 1f, animationSpec = tween(PocketMotion.PageScrollMillis)) { fraction, _ ->
                            if (page() != request) return@animate
                            val remaining = pageDistance(list.layoutInfo, request)
                            val step = if (previous < 1f) (fraction - previous) / (1f - previous) else 0f
                            scrollBy(remaining * step.coerceIn(0f, 1f))
                            previous = fraction
                        }
                    }
                }
                if (page() == request) settlePage(request, page)
            } finally {
                // A retarget keeps the edge painted until its replacement acquires the list.
                if (page() == null || page() == request) pageEdge = null
            }
        }
    }

    private fun anchorPage(layout: LazyListLayoutInfo, request: PageCursorTarget) {
        if (pageEdge?.direction == request.direction) return
        val row = layout.visibleItemsInfo.firstOrNull { it.index == request.index }
            ?: layout.visibleItemsInfo.firstOrNull { it.index == lastPlaced }
            ?: if (request.direction > 0) layout.visibleItemsInfo.last() else layout.visibleItemsInfo.first()
        pageEdge = EdgeHighlight(request.direction, rowHeights[row.key] ?: row.size)
    }

    private suspend fun scrollHeldPages(
        direction: Int, page: () -> PageCursorTarget?, repeatDirection: () -> Int
    ) {
        val viewport = list.layoutInfo.viewportSize.height
        val pace = CursorScrollPace(0f)
        list.scroll {
            while (true) {
                val elapsed = pace.elapsed(withFrameNanos { it })
                val latest = page()?.takeIf { it.direction == direction } ?: break
                if (if (direction > 0) !list.canScrollForward else !list.canScrollBackward) break
                val remaining = pageDistance(list.layoutInfo, latest) * direction
                if (remaining > 0.5f) {
                    scrollBy(pageRepeatStep(viewport, elapsed, remaining) * direction)
                } else if (repeatDirection() != direction) break
            }
        }
    }

    private fun pageDistance(layout: LazyListLayoutInfo, request: PageCursorTarget): Float {
        val (index, direction) = request
        layout.visibleItemsInfo.firstOrNull { it.index == index }?.let { row ->
            return pageEdgeAdjustment(row.offset, row.size, rowHeights[row.key] ?: row.size,
                layout.viewportStartOffset, layout.viewportEndOffset, direction).toFloat()
        }
        val first = layout.visibleItemsInfo.firstOrNull() ?: return 0f
        val last = layout.visibleItemsInfo.last()
        val average = (last.offset + last.size - first.offset).toFloat() / (last.index - first.index + 1)
        val edgeRow = if (index > last.index) last else first
        return (index - edgeRow.index) * average
    }

    private suspend fun settlePage(request: PageCursorTarget, page: () -> PageCursorTarget?) {
        if (page() != request) return
        val index = request.index
        val layout = list.layoutInfo
        if (index !in 0 until layout.totalItemsCount || layout.visibleItemsInfo.isEmpty()) return
        val row = layout.visibleItemsInfo.firstOrNull { it.index == index }
        if (row == null) jump(index, layout) { page() == request }
        else {
            val height = rowHeights[row.key] ?: row.size
            val adjustment = cursorScrollAdjustment(row.offset + row.size - height, height,
                layout.viewportStartOffset, layout.viewportEndOffset)
            if (adjustment != 0) list.scroll {
                if (page() == request) scrollBy(adjustment.toFloat())
            }
        }
        if (page() == request) lastPlaced = index
    }
}

internal fun pageRepeatStep(viewport: Int, elapsed: Float, remaining: Float): Float =
    (viewport * (1_000f / DIRECTION_REPEAT_INTERVAL_MS) * elapsed).coerceAtMost(remaining)

internal fun pageEdgeAdjustment(offset: Int, size: Int, cursorHeight: Int,
    viewportStart: Int, viewportEnd: Int, direction: Int
): Int = offset + size - if (direction > 0) viewportEnd else cursorHeight + viewportStart

internal fun gridScrollStep(offset: Int, distance: Int, speed: Float, elapsed: Float,
                           repeating: Boolean): Float {
    val velocity = if (repeating) maxOf(kotlin.math.abs(distance), kotlin.math.abs(offset)) *
        1_000f / DIRECTION_REPEAT_INTERVAL_MS else speed
    val step = velocity * elapsed
    return offset.toFloat().coerceIn(-step, step)
}

internal class CursorScrollPace(private val speed: Float) {
    private var previousFrame: Long? = null
    private var previousDirection = 0
    private var velocity = speed
    var wasRepeating = false
        private set

    fun elapsed(frame: Long): Float {
        val duration = previousFrame?.let { (frame - it) / 1_000_000_000f } ?: (1f / 120)
        previousFrame = frame
        return duration.coerceIn(0f, 1f / 45)
    }

    fun displacement(offset: Int, repeat: Int, elapsed: Float, rowHeight: Int): Float {
        val direction = offset.compareTo(0)
        if (direction == 0) return 0f
        val followingRepeat = repeat == direction
        if (followingRepeat && direction != previousDirection) {
            velocity = (rowHeight * 1_000f / DIRECTION_REPEAT_INTERVAL_MS).coerceAtMost(speed)
            previousDirection = direction
        }
        wasRepeating = wasRepeating || followingRepeat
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
internal fun Modifier.pocketEdge(cursor: PocketListCursor, color: Color, inset: androidx.compose.ui.unit.Dp = 0.dp): Modifier {
    val action by rememberUpdatedState(LocalPocketCursorAction.current)
    val appearance = LocalPanelAppearance.current
    return drawBehind {
        clipRect {
            cursor.motion.draw(this, cursor.placement(), action(), color, appearance.value.cursorRadius, inset = inset)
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
    list: LazyListState, index: Int?, automatic: Boolean = true, firstRow: Int = 0, pageDirection: Int = 0,
    grid: GridRows? = null, cellIndex: Int = 0, livePageTarget: (() -> PageCursorTarget?)? = null
): PocketListCursor {
    val target by rememberUpdatedState(index)
    val follow by rememberUpdatedState(automatic && pageDirection == 0)
    val pageTarget by rememberUpdatedState(livePageTarget)
    val repeatDirection by rememberUpdatedState(LocalPocketRepeatDirection.current)
    val speed = with(LocalDensity.current) { PocketMotion.ScrollDpPerSecond.dp.toPx() }
    val cell by rememberUpdatedState(cellIndex)
    val cursor = remember(list, firstRow, grid) { PocketListCursor(list, firstRow, grid, { cell }) { target } }
    val action by rememberUpdatedState(LocalPocketCursorAction.current)
    LaunchedEffect(cursor) { cursor.motion.follow(cursor::placement) { action() } }
    LaunchedEffect(cursor, speed) { cursor.follow({ follow && pageTarget?.invoke() == null }, speed) { repeatDirection() } }
    val pageRepeatDirection by rememberUpdatedState(LocalPocketPageRepeatDirection.current)
    LaunchedEffect(cursor) { cursor.followPages({ pageTarget?.invoke() }) { pageRepeatDirection() } }
    return cursor
}
