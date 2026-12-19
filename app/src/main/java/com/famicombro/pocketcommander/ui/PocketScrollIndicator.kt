package com.famicombro.pocketcommander.ui

import com.famicombro.pocketcommander.ui.theme.pocketColors

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

internal data class ScrollThumb(val start: Float, val length: Float)

internal fun scrollThumb(
    content: Int, viewport: Int, offset: Int, track: Float, minimum: Float,
    canGoBack: Boolean, canGoForward: Boolean
): ScrollThumb? {
    if (track <= 0f || viewport <= 0 || content <= viewport ||
        content == Int.MAX_VALUE || offset == Int.MAX_VALUE || viewport == Int.MAX_VALUE
    ) return null
    val thumb = (track * viewport / content).coerceIn(minimum.coerceAtMost(track), track)
    val ratio = when {
        !canGoBack -> 0f
        !canGoForward -> 1f
        else -> (offset.toFloat() / (content - viewport)).coerceIn(0f, 1f)
    }
    return ScrollThumb((track - thumb) * ratio, thumb)
}

internal fun LazyListLayoutInfo.hasMeaningfulScroll(minimumPixels: Int): Boolean {
    val first = visibleItemsInfo.firstOrNull() ?: return false
    val last = visibleItemsInfo.last()
    // Partial measurements cannot establish the range. Keep the indicator for hidden rows.
    if (first.index != 0 || last.index != totalItemsCount - 1) return true
    val viewport = viewportEndOffset.toLong() - viewportStartOffset
    if (viewport <= 0) return false
    val content = last.offset.toLong() + last.size - first.offset + beforeContentPadding + afterContentPadding
    val row = if (first.index == last.index) 0L else minOf(first.size.toLong(), last.size.toLong(), viewport)
    return content - viewport >= maxOf(minimumPixels.toLong(), row)
}

@Composable
internal fun Modifier.pocketScrollIndicator(state: LazyListState, sideGutter: Dp = 0.dp): Modifier {
    val orientation = remember(state) { derivedStateOf { state.layoutInfo.orientation } }
    val reverse = remember(state) { derivedStateOf { state.layoutInfo.reverseLayout } }
    return pocketScrollIndicator(
        state, MaterialTheme.colorScheme.onSurface, pocketColors.secondaryText,
        orientation = { orientation.value }, reversed = { reverse.value }, sideGutter = sideGutter, edgeInset = 0.dp,
        meaningfulScroll = { state.layoutInfo.hasMeaningfulScroll(it) }
    )
}

/** Place on the viewport, before verticalScroll or horizontalScroll. */
@Composable
internal fun Modifier.pocketScrollIndicator(
    state: ScrollableState, orientation: Orientation, reverseScrolling: Boolean = false,
    sideGutter: Dp = 0.dp, edgeInset: Dp = 0.dp
): Modifier = pocketScrollIndicator(
    state, MaterialTheme.colorScheme.onSurface, pocketColors.secondaryText,
    orientation = { orientation }, reversed = { reverseScrolling }, sideGutter = sideGutter, edgeInset = edgeInset,
    meaningfulScroll = { minimum -> state !is ScrollState || state.maxValue in minimum until Int.MAX_VALUE }
)

@Composable
internal fun Modifier.pocketVerticalScroll(
    state: ScrollState = rememberScrollState(), enabled: Boolean = true,
    sideGutter: Dp = 0.dp, edgeInset: Dp = 0.dp
): Modifier = pocketScrollIndicator(state, Orientation.Vertical, sideGutter = sideGutter, edgeInset = edgeInset)
    .verticalScroll(state, enabled = enabled)

private fun Modifier.pocketScrollIndicator(
    state: ScrollableState, foreground: Color, trackColor: Color,
    orientation: () -> Orientation, reversed: () -> Boolean, sideGutter: Dp, edgeInset: Dp,
    meaningfulScroll: (minimumPixels: Int) -> Boolean
): Modifier = drawWithCache {
    val vertical = orientation() == Orientation.Vertical
    val reverse = reversed() xor (!vertical && layoutDirection == LayoutDirection.Rtl)
    val length = if (vertical) size.height else size.width
    val crossSize = (if (vertical) size.width else size.height) + sideGutter.toPx()
    val cross = (crossSize - 2.dp.toPx()).coerceAtLeast(0f)
    val inset = edgeInset.toPx().coerceAtMost(length / 4f)
    val span = length - inset * 2
    val capSize = minOf(4.dp.toPx(), span / 4f, crossSize / 2f)
    val trackStart = inset + minOf(7.dp.toPx(), span / 3f)
    val trackEnd = length - trackStart
    val railWidth = 1.dp.toPx()
    val thumbWidth = 2.dp.toPx()
    val minimumThumb = 10.dp.toPx()
    val minimumTravel = 8.dp.toPx().roundToInt().coerceAtLeast(1)

    fun point(along: Float, across: Float = cross) =
        if (vertical) Offset(across, along) else Offset(along, across)

    fun arrow(tip: Float, base: Float): Path {
        val top = point(tip)
        val left = point(base, (cross - capSize / 2).coerceAtLeast(0f))
        val right = point(base, (cross + capSize / 2).coerceAtMost(crossSize))
        return Path().apply {
            moveTo(top.x, top.y)
            lineTo(left.x, left.y)
            lineTo(right.x, right.y)
            close()
        }
    }

    val startArrow = arrow(inset, inset + capSize)
    val endArrow = arrow(length - inset, length - inset - capSize)
    onDrawWithContent {
        drawContent()
        val back = state.canScrollBackward
        val forward = state.canScrollForward
        if ((!back && !forward) || length <= 0f || crossSize <= 0f || !meaningfulScroll(minimumTravel)) return@onDrawWithContent
        val rail = trackColor.copy(alpha = .28f)
        val ink = foreground.copy(alpha = .76f)
        drawLine(rail, point(trackStart), point(trackEnd), railWidth, StrokeCap.Round)
        state.scrollIndicatorState?.let { metrics ->
            val track = trackEnd - trackStart
            val thumb = scrollThumb(metrics.contentSize, metrics.viewportSize, metrics.scrollOffset,
                track, minimumThumb, back, forward)
            if (thumb != null) {
                val start = if (reverse) track - thumb.start - thumb.length else thumb.start
                drawLine(ink, point(trackStart + start), point(trackStart + start + thumb.length),
                    thumbWidth, StrokeCap.Round)
            }
        }
        if (if (reverse) forward else back) drawPath(startArrow, ink)
        if (if (reverse) back else forward) drawPath(endArrow, ink)
    }
}
