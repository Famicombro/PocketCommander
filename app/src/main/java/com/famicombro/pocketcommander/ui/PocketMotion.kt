package com.famicombro.pocketcommander.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.remember
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.clearAndSetSemantics

internal enum class PocketMotion(val enter: Int, val exit: Int, val startScale: Float, val offset: Int) {
    Dialog(160, 115, .97f, 6),
    Menu(130, 105, .985f, 4),
    Screen(145, 0, 1f, 0);

    companion object {
        const val CursorMillis = 75
        const val PanelSwitchMillis = 150
        val PanelDepthEasing = CubicBezierEasing(.24f, .08f, .76f, .92f)
        val PanelSlide = 8.dp
        const val ScrollDpPerSecond = 1_050
        const val PageScrollMillis = 150
    }
}

@Composable
internal fun rememberPocketPanelSwitch(
    active: PanelId, duration: Int = PocketMotion.PanelSwitchMillis,
    easing: Easing = LinearOutSlowInEasing
): State<Float> {
    val target = if (active == PanelId.FIRST) 0f else 1f
    if (duration == 0 || !android.animation.ValueAnimator.areAnimatorsEnabled()) return rememberUpdatedState(target)
    return animateFloatAsState(target, tween(duration, easing = easing),
        label = "Active panel")
}

internal fun State<Float>.panelEmphasis(id: PanelId): Float =
    if (id == PanelId.FIRST) 1f - value else value

internal fun Modifier.pocketPanelSlide(id: PanelId, transition: State<Float>): Modifier =
    clipToBounds().graphicsLayer {
        val remaining = 1f - transition.panelEmphasis(id)
        val direction = if (id == PanelId.FIRST) -1 else 1
        translationX = direction * remaining * PocketMotion.PanelSlide.toPx()
        alpha = 1f - remaining * 0.18f
    }

/** Only the layer changes on a frame. Layout and logical focus stay in the caller. */
internal fun Modifier.pocketEnter(style: PocketMotion, target: Any = Unit, animateInitial: Boolean = true): Modifier = composed {
    val enabled = android.animation.ValueAnimator.areAnimatorsEnabled()
    val mounted = remember { RetainedOverlay<Any>() }
    val progress = remember(target, style) { Animatable(if (enabled && (animateInitial || mounted.value != null)) 0f else 1f) }
    SideEffect { mounted.value = target }
    LaunchedEffect(progress) {
        progress.animateTo(1f, tween(style.enter, easing = LinearOutSlowInEasing))
    }
    graphicsLayer {
        val fraction = progress.value
        alpha = fraction
        scaleX = style.startScale + (1f - style.startScale) * fraction
        scaleY = scaleX
        translationY = style.offset.dp.toPx() * (1f - fraction)
    }
}

/**
 * Keeps an overlay composed while it leaves. Its caller removes input modifiers and effects
 * as soon as the logical value is null. A new overlay interrupts the exit.
 */
@Composable
internal fun <T : Any> PocketOverlay(
    value: T?,
    style: PocketMotion,
    retainOnExit: Boolean = true,
    content: @Composable BoxScope.(T, Boolean) -> Unit
) {
    val retained = remember { RetainedOverlay<T>() }
    SideEffect { if (value != null) retained.value = value }
    val visible = value != null
    val enabled = android.animation.ValueAnimator.areAnimatorsEnabled()
    val progress = animateFloatAsState(
        if (visible) 1f else 0f,
        tween(if (!enabled) 0 else if (visible) style.enter else style.exit,
            easing = if (visible) LinearOutSlowInEasing else FastOutLinearInEasing),
        label = "Pocket overlay"
    )
    val leaving = remember(progress) { derivedStateOf { progress.value > 0f } }
    val drawn = value ?: retained.value.takeIf { retainOnExit && enabled && leaving.value }
    if (drawn == null) SideEffect { retained.value = null }
    if (drawn != null) {
        CompositionLocalProvider(
            LocalPocketOverlay provides PocketOverlayMotion(style, progress, enabled),
            LocalPocketInteractive provides visible
        ) {
            Box(if (visible) Modifier else Modifier.clearAndSetSemantics { }) { content(drawn, visible) }
        }
    }
}

private class RetainedOverlay<T> { var value: T? = null }

internal val LocalPocketInteractive = compositionLocalOf { true }
private data class PocketOverlayMotion(val style: PocketMotion, val progress: State<Float>, val enabled: Boolean)
private val LocalPocketOverlay = compositionLocalOf<PocketOverlayMotion?> { null }

@Composable
internal fun Modifier.pocketOverlaySurface(): Modifier {
    val motion = LocalPocketOverlay.current ?: return pocketEnter(PocketMotion.Dialog)
    if (!motion.enabled) return this
    return graphicsLayer {
        val fraction = motion.progress.value
        alpha = fraction
        scaleX = motion.style.startScale + (1f - motion.style.startScale) * fraction
        scaleY = scaleX
        translationY = motion.style.offset.dp.toPx() * (1f - fraction)
    }
}

@Composable
internal fun Modifier.pocketScrim(): Modifier {
    val motion = LocalPocketOverlay.current ?: return this
    if (!motion.enabled) return this
    return graphicsLayer { alpha = motion.progress.value }
}
