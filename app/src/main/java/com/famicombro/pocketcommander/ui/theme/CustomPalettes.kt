package com.famicombro.pocketcommander.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver

// Original swatches and attribution references in assets/theme-licenses.txt.
internal fun ThemeMode.customPalette(): Pair<ColorScheme, PocketColors>? = when (this) {
    ThemeMode.SYSTEM, ThemeMode.LIGHT, ThemeMode.DARK -> null
    ThemeMode.SOLARIZED_LIGHT, ThemeMode.SOLARIZED_DARK -> {
        val dark = this == ThemeMode.SOLARIZED_DARK
        palette(
            dark,
            background = if (dark) Color(0xFF002B36) else Color(0xFFFDF6E3),
            raised = if (dark) Color(0xFF073642) else Color(0xFFEEE8D5),
            text = if (dark) Color(0xFFFDF6E3) else Color(0xFF002B36),
            detail = if (dark) Color(0xFFEEE8D5) else Color(0xFF073642),
            blue = Color(0xFF268BD2), red = Color(0xFFDC322F),
            aqua = Color(0xFF2AA198), gold = Color(0xFFB58900)
        )
    }
    ThemeMode.GRUVBOX_LIGHT, ThemeMode.GRUVBOX_DARK -> {
        val dark = this == ThemeMode.GRUVBOX_DARK
        palette(
            dark,
            background = if (dark) Color(0xFF282828) else Color(0xFFFBF1C7),
            raised = if (dark) Color(0xFF3C3836) else Color(0xFFEBDBB2),
            text = if (dark) Color(0xFFFBF1C7) else Color(0xFF282828),
            detail = if (dark) Color(0xFFEBDBB2) else Color(0xFF3C3836),
            blue = if (dark) Color(0xFF83A598) else Color(0xFF076678),
            red = if (dark) Color(0xFFFB4934) else Color(0xFF9D0006),
            aqua = if (dark) Color(0xFF8EC07C) else Color(0xFF427B58),
            gold = if (dark) Color(0xFFFABD2F) else Color(0xFFB57614)
        )
    }
}

private fun palette(
    dark: Boolean, background: Color, raised: Color, text: Color, detail: Color,
    blue: Color, red: Color, aqua: Color, gold: Color
): Pair<ColorScheme, PocketColors> {
    // Keep small accent text readable even inside the tinted cursor.
    fun Color.over(base: Color, alpha: Float) = copy(alpha = alpha).compositeOver(base)
    fun ink(color: Color) = color.over(text, .38f)
    val primary = ink(blue)
    val secondary = ink(aqua)
    val tertiary = ink(gold)
    val error = ink(red)
    val cursor = blue.over(background, .32f)
    val highlight = gold.over(background, .24f)
    val warning = red.over(background, .2f)
    val scheme = (if (dark) darkColorScheme() else lightColorScheme()).copy(
        primary = primary, onPrimary = background, primaryContainer = cursor, onPrimaryContainer = text,
        inversePrimary = background,
        secondary = secondary, onSecondary = background, secondaryContainer = cursor, onSecondaryContainer = text,
        tertiary = tertiary, onTertiary = background, tertiaryContainer = highlight, onTertiaryContainer = text,
        background = background, onBackground = text, surface = background, onSurface = text,
        surfaceVariant = raised, onSurfaceVariant = detail, surfaceTint = primary,
        inverseSurface = text, inverseOnSurface = background,
        error = error, onError = background, errorContainer = warning, onErrorContainer = text,
        outline = detail.over(background, .7f), outlineVariant = detail.over(background, .32f),
        scrim = Color.Black, surfaceBright = if (dark) raised else background,
        surfaceDim = if (dark) background else raised, surfaceContainerLowest = background,
        surfaceContainerLow = raised.over(background, .5f), surfaceContainer = raised,
        surfaceContainerHigh = raised, surfaceContainerHighest = raised,
        primaryFixed = cursor, primaryFixedDim = cursor, onPrimaryFixed = text, onPrimaryFixedVariant = detail,
        secondaryFixed = raised, secondaryFixedDim = raised, onSecondaryFixed = text, onSecondaryFixedVariant = detail,
        tertiaryFixed = highlight, tertiaryFixedDim = highlight, onTertiaryFixed = text, onTertiaryFixedVariant = detail
    )
    return scheme to PocketColors.from(scheme).copy(
        firstPanel = blue, secondPanel = red, selection = tertiary, extension = secondary,
        detectedBackground = aqua.over(background, .25f), detectedText = text
    )
}
