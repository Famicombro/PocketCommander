package com.famicombro.pocketcommander.ui

import android.animation.ValueAnimator
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.abs

internal val LocalPocketCursorAction = staticCompositionLocalOf<() -> Long> { { 0L } }

internal data class CursorPlacement(
    val index: Int, val count: Int, val bounds: Rect, val slides: Boolean = true
)

internal fun cursorSlidesBetween(from: Int, to: Int, count: Int): Boolean =
    from >= 0 && to >= 0 && from != to && (count <= 2 || abs(from - to) != count - 1)

internal class PocketCursorMotion {
    private var destination by mutableStateOf<CursorPlacement?>(null)
    private var origin by mutableStateOf<Rect?>(null)
    private var fraction by mutableFloatStateOf(1f)
    private var settledAction by mutableLongStateOf(0L)

    suspend fun follow(placement: () -> CursorPlacement?, action: () -> Long) {
        snapshotFlow { Pair(placement(), action()) }.collectLatest { (next, command) ->
            val previous = destination
            val start = currentBounds()
            val slides = command == settledAction && canMove(previous, next) && start != null &&
                ValueAnimator.areAnimatorsEnabled()
            settledAction = command
            destination = next
            origin = start.takeIf { slides }
            fraction = if (slides) 0f else 1f
            if (slides) {
                animate(0f, 1f, animationSpec = tween(PocketMotion.CursorMillis, easing = LinearOutSlowInEasing)) { value, _ ->
                    fraction = value
                }
                origin = null
            }
        }
    }

    private fun canMove(previous: CursorPlacement?, next: CursorPlacement?): Boolean =
        previous != null && next != null && previous.slides && next.slides &&
            previous.count == next.count && cursorSlidesBetween(previous.index, next.index, next.count)

    private fun currentBounds(): Rect? {
        val end = destination?.bounds ?: return null
        val start = origin ?: return end
        val t = fraction
        return Rect(start.left + (end.left - start.left) * t, start.top + (end.top - start.top) * t,
            start.right + (end.right - start.right) * t, start.bottom + (end.bottom - start.bottom) * t)
    }

    fun draw(scope: DrawScope, next: CursorPlacement?, command: Long, color: Color, radius: Dp, stroke: Dp = 0.dp, inset: Dp = 0.dp) = with(scope) {
        if (next == null) return@with
        val current = destination
        val bounds = when {
            command != settledAction || !next.slides -> next.bounds
            (current != next || origin != null) && !ValueAnimator.areAnimatorsEnabled() -> next.bounds
            current == next || canMove(current, next) -> currentBounds() ?: next.bounds
            else -> next.bounds
        }
        val padding = inset.toPx().coerceIn(0f, minOf(bounds.width, bounds.height) / 2f)
        drawPocketCursor(Rect(bounds.left + padding, bounds.top + padding, bounds.right - padding, bounds.bottom - padding), color, radius, stroke)
    }
}

internal fun DrawScope.drawPocketCursor(bounds: Rect, color: Color, radius: Dp, stroke: Dp = 0.dp) {
    val width = stroke.toPx()
    val inset = width / 2f
    val dimensions = Size(bounds.width - width, bounds.height - width)
    if (dimensions.minDimension <= 0f) return
    val top = Offset(bounds.left + inset, bounds.top + inset)
    val corners = CornerRadius((radius.toPx() - inset).coerceIn(0f, dimensions.minDimension / 2f))
    if (width > 0) drawRoundRect(color, top, dimensions, corners, style = Stroke(width))
    else drawRoundRect(color, top, dimensions, corners)
}

@Composable
internal fun Modifier.pocketCursor(focused: Boolean, highlight: Color, stroke: Dp = 0.dp): Modifier {
    if (!focused) return this
    val appearance = LocalPanelAppearance.current
    return drawBehind {
        drawPocketCursor(Rect(Offset.Zero, size), highlight, appearance.value.cursorRadius, stroke)
    }
}

/** Measures the actual touch targets so wrapped rows and large text use the same coordinates as the cursor. */
internal class PocketCursorGroup(private val selection: () -> Pair<Any?, List<Any>>) {
    private var parent: LayoutCoordinates? = null
    private val bounds = mutableStateMapOf<Any, Rect>()
    private val children = mutableMapOf<Any, LayoutCoordinates>()

    fun setParent(coordinates: LayoutCoordinates) {
        parent = coordinates
        children.forEach { (key, child) -> if (child.isAttached) measure(key, child) }
    }

    fun place(key: Any, coordinates: LayoutCoordinates) {
        children[key] = coordinates
        measure(key, coordinates)
    }

    private fun measure(key: Any, coordinates: LayoutCoordinates) {
        val root = parent?.takeIf { it.isAttached } ?: return
        val top = root.localPositionOf(coordinates, Offset.Zero)
        bounds[key] = Rect(top, Size(coordinates.size.width.toFloat(), coordinates.size.height.toFloat()))
    }

    private val target = derivedStateOf {
        val (key, order) = selection()
        val index = order.indexOf(key)
        bounds[key]?.takeIf { index >= 0 }?.let { CursorPlacement(index, order.size, it) }
    }

    fun placement(): CursorPlacement? = target.value
}

@Composable
internal fun rememberPocketCursorGroup(selected: Any?, order: List<Any>): PocketCursorGroup {
    val selection by rememberUpdatedState(Pair(selected, order))
    return remember { PocketCursorGroup { selection } }
}

@Composable
internal fun Modifier.pocketCursorGroup(group: PocketCursorGroup, color: Color, stroke: Dp = 0.dp, inset: Dp = 0.dp): Modifier {
    val motion = remember(group) { PocketCursorMotion() }
    val appearance = LocalPanelAppearance.current
    val action by rememberUpdatedState(LocalPocketCursorAction.current)
    LaunchedEffect(motion) { motion.follow(group::placement) { action() } }
    return onGloballyPositioned(group::setParent).drawBehind {
        motion.draw(this, group.placement(), action(), color, appearance.value.cursorRadius, stroke, inset)
    }
}

internal fun Modifier.pocketCursorTarget(group: PocketCursorGroup, key: Any): Modifier =
    onGloballyPositioned { group.place(key, it) }
