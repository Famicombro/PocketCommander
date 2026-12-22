package com.famicombro.pocketcommander.ui

import android.animation.ValueAnimator
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.famicombro.pocketcommander.R
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

internal enum class SingleMotion(val title: Int) {
    STANDARD(R.string.theme_standard), PUSH(R.string.motion_push), FADE(R.string.motion_fade),
    PARALLAX(R.string.motion_parallax), CUBE(R.string.motion_cube), NONE(R.string.motion_none)
}

internal enum class DualMotion(val title: Int) {
    STANDARD(R.string.theme_standard), BREATHING(R.string.motion_breathing), PULSE(R.string.motion_pulse),
    SWEEP(R.string.motion_sweep), NEON(R.string.motion_neon), NONE(R.string.motion_none)
}

internal data class PanelMotion(
    val single: SingleMotion = SingleMotion.STANDARD,
    val dual: DualMotion = DualMotion.STANDARD
) {
    companion object {
        fun restore(single: String?, dual: String?) = PanelMotion(
            SingleMotion.entries.firstOrNull { it.name == single } ?: SingleMotion.STANDARD,
            DualMotion.entries.firstOrNull { it.name == dual } ?: DualMotion.STANDARD
        )
    }
}

internal val LocalDualMotion = compositionLocalOf { DualMotion.STANDARD }

@Composable
internal fun PocketPanelLayout(
    active: PanelId, single: PanelId, dual: Boolean, motion: PanelMotion,
    content: @Composable RowScope.(PanelId, Boolean, State<Float>) -> Unit
) {
    val enabled = ValueAnimator.areAnimatorsEnabled()
    val one = if (enabled) motion.single else SingleMotion.NONE
    val two = if (enabled) motion.dual else DualMotion.NONE
    val disabled = if (dual) two == DualMotion.NONE else one == SingleMotion.NONE
    val standard = if (dual) two == DualMotion.STANDARD else one == SingleMotion.STANDARD
    val depthOrFade = !dual && !standard && !disabled && one != SingleMotion.PUSH
    val duration = when {
        depthOrFade -> 220
        disabled -> 0
        standard -> PocketMotion.PanelSwitchMillis
        else -> 200
    }
    val phase = rememberPocketPanelSwitch(
        if (dual) active else single, duration,
        if (depthOrFade) PocketMotion.PanelDepthEasing else LinearOutSlowInEasing
    )
    if (dual || standard || disabled) {
        CompositionLocalProvider(LocalDualMotion provides two) {
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (dual) {
                    for (id in PanelId.entries) key(id) { content(id, true, phase) }
                } else key(single) { content(single, false, phase) }
            }
        }
        return
    }

    // One shared phase reverses in place. Only compose the other panel while it is visible.
    val moving by remember(phase, single) { derivedStateOf { phase.panelEmphasis(single) < 1f } }
    val panelShape = RoundedCornerShape(LocalPanelAppearance.current.value.outlineRadius)
    Box(Modifier.fillMaxSize().clipToBounds()) {
        for (id in PanelId.entries) {
            if (id != single && !moving) continue
            key(id) {
                val input = if (id == single) Modifier else Modifier.clearAndSetSemantics {}.pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                    }
                }
                val settled = rememberUpdatedState(if (id == PanelId.FIRST) 0f else 1f)
                val fadeIn = one == SingleMotion.FADE && id == single
                Row(Modifier.fillMaxSize().zIndex(if (fadeIn) 1f else 0f).graphicsLayer {
                    shape = panelShape
                    clip = true
                    val left = id == PanelId.FIRST
                    val distance = (1f - phase.panelEmphasis(id)) * if (left) -1f else 1f
                    when (one) {
                        SingleMotion.PUSH -> translationX = size.width * distance
                        SingleMotion.FADE -> {
                            // Fade through the background, even for two identical directories.
                            val visibility = ((phase.panelEmphasis(id) - .42f) / .58f).coerceIn(0f, 1f)
                            alpha = visibility * visibility * (3f - 2f * visibility)
                        }
                        SingleMotion.PARALLAX -> {
                            // L1 recedes behind R1. Keeping the layers fixed makes reversal continuous.
                            if (left) {
                                scaleX = 1f - .22f * phase.value
                                scaleY = scaleX
                                translationX = -.16f * size.width * phase.value
                                alpha = 1f - .62f * phase.value
                            } else {
                                translationX = size.width * distance
                                shadowElevation = 10.dp.toPx() * 4f * phase.value * (1f - phase.value)
                            }
                        }
                        SingleMotion.CUBE -> {
                            // Project the shared edge of a rotating square onto the panel axis.
                            val angle = phase.value * PI / 2
                            val edge = .5f + .5f * (cos(angle) - sin(angle)).toFloat()
                            val pivot = if (left) 1f else 0f
                            transformOrigin = TransformOrigin(pivot, .5f)
                            cameraDistance = size.width * 1.65f
                            rotationY = 90f * distance
                            translationX = size.width * (edge - pivot)
                            scaleY = 1f - .10f * sin(2 * angle).toFloat()
                            alpha = 1f - .48f * distance * distance
                        }
                        else -> Unit
                    }
                }.background(MaterialTheme.colorScheme.background).then(input)) { content(id, false, settled) }
            }
        }
    }
}

@Composable
internal fun Modifier.animatedPanelBorder(
    effect: DualMotion, active: Boolean, appearance: State<PanelAppearance>, accent: Color,
    quiet: Color, id: PanelId, transition: State<Float>
): Modifier {
    val view = LocalView.current
    val breath = remember { Animatable(0f) }
    if (active && effect == DualMotion.BREATHING) {
        LaunchedEffect(view) {
            view.findViewTreeLifecycleOwner()?.lifecycle?.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (ValueAnimator.areAnimatorsEnabled()) {
                    breath.animateTo(1f, tween(1250, easing = FastOutSlowInEasing))
                    breath.animateTo(0f, tween(1250, easing = FastOutSlowInEasing))
                }
            }
        }
    }
    // Cache the rounded perimeter and isolate list drawing in a child layer.
    return drawWithCache {
        val radius = appearance.value.outlineRadius
        val bounds = Rect(Offset.Zero, size)
        val track = if (effect == DualMotion.SWEEP && size.minDimension > 4.dp.toPx()) {
            val inset = 1.5.dp.toPx()
            val curve = (radius.toPx() - inset).coerceAtLeast(0f)
            PathMeasure().apply {
                setPath(Path().apply { addRoundRect(RoundRect(bounds.deflate(inset), CornerRadius(curve))) }, true)
            }
        } else null
        val segment = Path()
        val stroke = Stroke(3.dp.toPx(), cap = StrokeCap.Round)
        onDrawWithContent {
            drawContent()
            val amount = transition.panelEmphasis(id)
            val flash = if (active) sin(PI * amount).toFloat() else 0f
            val glow = when (effect) {
                DualMotion.BREATHING -> if (active) breath.value else 0f
                DualMotion.PULSE -> flash
                DualMotion.NEON -> amount
                else -> 0f
            }
            if (glow > 0f) {
                // Shape only the halo. The contour follows the original animation.
                val halo = if (effect == DualMotion.BREATHING) glow * (.72f + .46f * glow) else glow
                for (width in 6 downTo 3) {
                    drawPocketCursor(bounds, accent.copy(alpha = accent.alpha * halo * .32f / (width - 1)), radius, width.dp)
                }
            }
            val base = lerp(quiet, accent, amount)
            drawPocketCursor(bounds, lerp(base, Color.White, .27f * glow), radius, (1f + amount + glow).dp)
            if (track != null && active && amount > 0f && amount < 1f) {
                val head = amount * 1.22f
                segment.reset()
                track.getSegment((head - .22f).coerceAtLeast(0f) * track.length,
                    head.coerceAtMost(1f) * track.length, segment, true)
                drawPath(segment, lerp(accent, Color.White, .78f), style = stroke)
            }
        }
    }.graphicsLayer {}
}
