package com.famicombro.pocketcommander.ui

import com.famicombro.pocketcommander.ui.theme.pocketColors

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Slider
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.famicombro.pocketcommander.R
import kotlin.math.roundToInt

internal const val DEFAULT_PANEL_RADIUS = 8
internal const val MAX_PANEL_RADIUS = 32

internal data class PanelAppearance(val rounded: Boolean = true, val radius: Int = DEFAULT_PANEL_RADIUS) {
    val outlineRadius: Dp get() = if (rounded) radius.dp else 0.dp
    val cursorRadius: Dp get() = outlineRadius / 2f
}

internal val LocalPanelAppearance = staticCompositionLocalOf<State<PanelAppearance>> { mutableStateOf(PanelAppearance()) }

internal fun Modifier.panelOutline(color: Color, width: Dp, radius: Dp): Modifier = drawWithContent {
    drawContent()
    drawPocketCursor(Rect(Offset.Zero, size), color, radius, width)
}

@Composable
internal fun Modifier.filePanelOutline(
    id: PanelId, active: Boolean, dual: Boolean, transition: State<Float>
): Modifier {
    val appearance = LocalPanelAppearance.current
    val accent = panelColor(id)
    val quiet = lerp(accent, pocketColors.divider, 0.2f).copy(alpha = 0.65f)
    val effect = LocalDualMotion.current
    if (dual && effect != DualMotion.STANDARD && effect != DualMotion.NONE) {
        return animatedPanelBorder(effect, active, appearance, accent, quiet, id, transition)
    }
    return drawWithContent {
        drawContent()
        val emphasis = if (dual) transition.panelEmphasis(id) else if (active) 1f else 0f
        val color = if (dual) lerp(quiet, accent, emphasis) else accent
        // The outgoing panel loses focus before it leaves the viewport.
        val outlineRadius = appearance.value.outlineRadius
        drawPocketCursor(Rect(Offset.Zero, size), color,
            outlineRadius, (1f + emphasis).dp)
    }
}

@Composable
internal fun PanelRadiusRow(
    appearance: PanelAppearance,
    activePanel: PanelId,
    focused: Boolean,
    onValueChange: (Int) -> Unit,
    onFinished: () -> Unit
) {
    val label = stringResource(R.string.panel_corner_radius)
    Column {
        SettingsMenuRow(label, R.drawable.ic_panel_rounded, focused,
            trailing = stringResource(R.string.panel_corner_radius_value, appearance.radius))
        Row(
            Modifier.fillMaxWidth().padding(start = 44.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Slider(
                value = appearance.radius.toFloat(),
                onValueChange = { onValueChange(it.roundToInt()) },
                onValueChangeFinished = onFinished,
                valueRange = 0f..MAX_PANEL_RADIUS.toFloat(),
                steps = MAX_PANEL_RADIUS - 1,
                enabled = appearance.rounded,
                modifier = Modifier.weight(1f)
                    .focusProperties { canFocus = false }
                    .semantics { contentDescription = label }
            )
            val highlight = pocketColors.cursor
            Box(Modifier.padding(start = 12.dp).size(width = 48.dp, height = 34.dp)
                .panelOutline(panelColor(activePanel), 2.dp, appearance.outlineRadius / 2f),
                contentAlignment = Alignment.Center) {
                Box(Modifier.size(width = 36.dp, height = 16.dp).drawBehind {
                    drawPocketCursor(Rect(Offset.Zero, size), highlight, appearance.cursorRadius / 2f)
                })
            }
        }
    }
}
