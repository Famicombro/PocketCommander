package com.famicombro.pocketcommander.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver

// Pocket Commander PZDT swatches are documented in SPEC.md. Third-party sources are in assets/theme-licenses.txt.
internal fun ThemeMode.customPalette(): Pair<ColorScheme, PocketColors>? = when (this) {
    ThemeMode.SYSTEM, ThemeMode.LIGHT, ThemeMode.DARK -> null
    ThemeMode.PZDT_LIGHT -> palette(
        dark = false, background = Color(0xFFFFF4DE), raised = Color(0xFFF2E2C3),
        text = Color(0xFF30262B), detail = Color(0xFF584947),
        blue = Color(0xFF2365A1), red = Color(0xFFB43139),
        aqua = Color(0xFF146044), gold = Color(0xFF754600),
        accentStrength = 1f, primaryInk = Color(0xFF92204F), cursorFill = Color(0xFFDFCFED)
    )
    ThemeMode.PZDT_DARK -> palette(
        dark = true, background = Color(0xFF231F23), raised = Color(0xFF332D32),
        text = Color(0xFFFFF1DC), detail = Color(0xFFD7C8BD),
        blue = Color(0xFF70C8FF), red = Color(0xFFFF7067),
        aqua = Color(0xFF8FE6AC), gold = Color(0xFFFFD36D),
        accentStrength = 1f, primaryInk = Color(0xFFFF92BD), cursorFill = Color(0xFF463654)
    )
    ThemeMode.DMG_01 -> palette(
        dark = true, background = Color(0xFF20251B), raised = Color(0xFF303A26),
        text = Color(0xFFC4CF83), detail = Color(0xFFB1BC78),
        blue = Color(0xFF80B7DC), red = Color(0xFFEF8173),
        aqua = Color(0xFFB9CD76), gold = Color(0xFFE7D473),
        accentStrength = 1f, primaryInk = Color(0xFFA4B85A), cursorFill = Color(0xFF3B4629)
    )
    ThemeMode.DRACULA -> palette(
        dark = true, background = Color(0xFF282A36), raised = Color(0xFF44475A),
        text = Color(0xFFF8F8F2), detail = Color(0xFFF8F8F2),
        blue = Color(0xFF8BE9FD), red = Color(0xFFFF5555),
        aqua = Color(0xFFBD93F9), gold = Color(0xFFF1FA8C), cursorAlpha = .23f
    )
    ThemeMode.NORD -> palette(
        dark = true, background = Color(0xFF2E3440), raised = Color(0xFF3B4252),
        text = Color(0xFFECEFF4), detail = Color(0xFFD8DEE9),
        blue = Color(0xFF81A1C1), red = Color(0xFFBF616A),
        aqua = Color(0xFF88C0D0), gold = Color(0xFFEBCB8B), cursorAlpha = .26f
    )
    ThemeMode.EVERFOREST_LIGHT -> palette(
        dark = false, background = Color(0xFFFDF6E3), raised = Color(0xFFF4F0D9),
        text = Color(0xFF5C6A72).shade(.5f), detail = Color(0xFF5C6A72).shade(),
        blue = Color(0xFF3A94C5), red = Color(0xFFF85552),
        aqua = Color(0xFF35A77C), gold = Color(0xFFDFA000), cursorAlpha = .18f
    )
    ThemeMode.EVERFOREST_DARK -> palette(
        dark = true, background = Color(0xFF2D353B), raised = Color(0xFF343F44),
        text = Color(0xFFD3C6AA).lighten(.46f), detail = Color(0xFFD3C6AA).lighten(.28f),
        blue = Color(0xFF7FBBB3), red = Color(0xFFE67E80),
        aqua = Color(0xFF83C092), gold = Color(0xFFDBBC7F), cursorAlpha = .22f
    )
    ThemeMode.ONE_LIGHT -> palette(
        dark = false, background = Color(0xFFFAFAFA), raised = Color(0xFFF0F0F0),
        text = Color(0xFF383A42), detail = Color(0xFF383A42),
        blue = Color(0xFF4078F2), red = Color(0xFFE45649),
        aqua = Color(0xFF0184BC), gold = Color(0xFF986801), cursorAlpha = .28f
    )
    ThemeMode.ONE_DARK -> palette(
        dark = true, background = Color(0xFF282C34), raised = Color(0xFF31353F),
        text = Color(0xFFABB2BF).lighten(.46f), detail = Color(0xFFABB2BF).lighten(.28f),
        blue = Color(0xFF61AFEF), red = Color(0xFFE86671),
        aqua = Color(0xFF56B6C2), gold = Color(0xFFE5C07B), cursorAlpha = .21f
    )
    ThemeMode.CATPPUCCIN_LATTE -> palette(
        dark = false, background = Color(0xFFEFF1F5), raised = Color(0xFFE6E9EF),
        text = Color(0xFF4C4F69).shade(), detail = Color(0xFF5C5F77).shade(),
        blue = Color(0xFF1E66F5), red = Color(0xFFD20F39),
        aqua = Color(0xFF179299), gold = Color(0xFFDF8E1D), cursorAlpha = .24f
    )
    ThemeMode.CATPPUCCIN_MOCHA -> palette(
        dark = true, background = Color(0xFF1E1E2E), raised = Color(0xFF181825),
        text = Color(0xFFCDD6F4), detail = Color(0xFFBAC2DE),
        blue = Color(0xFF89B4FA), red = Color(0xFFF38BA8),
        aqua = Color(0xFF94E2D5), gold = Color(0xFFF9E2AF)
    )
    ThemeMode.TOKYO_NIGHT_DAY -> palette(
        dark = false, background = Color(0xFFE1E2E7), raised = Color(0xFFD0D5E3),
        text = Color(0xFF3760BF).shade(), detail = Color(0xFF6172B0).shade(),
        blue = Color(0xFF2E7DE9), red = Color(0xFFF52A65),
        aqua = Color(0xFF007197), gold = Color(0xFF8C6C3E), cursorAlpha = .22f
    )
    ThemeMode.TOKYO_NIGHT_STORM -> palette(
        dark = true, background = Color(0xFF24283B), raised = Color(0xFF1F2335),
        text = Color(0xFFC0CAF5), detail = Color(0xFFA9B1D6),
        blue = Color(0xFF7AA2F7), red = Color(0xFFF7768E),
        aqua = Color(0xFF7DCFFF), gold = Color(0xFFE0AF68), cursorAlpha = .22f
    )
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

// Deepen the original light-theme foregrounds for small text over tinted rows.
private fun Color.shade(amount: Float = .42f) = Color.Black.copy(alpha = amount).compositeOver(this)

private fun Color.lighten(amount: Float) = Color.White.copy(alpha = amount).compositeOver(this)

private fun palette(
    dark: Boolean, background: Color, raised: Color, text: Color, detail: Color,
    blue: Color, red: Color, aqua: Color, gold: Color,
    cursorAlpha: Float = .32f, accentStrength: Float = .38f,
    primaryInk: Color? = null, cursorFill: Color? = null
): Pair<ColorScheme, PocketColors> {
    // Keep small accent text readable even inside the tinted cursor.
    fun Color.over(base: Color, alpha: Float) = copy(alpha = alpha).compositeOver(base)
    fun ink(color: Color) = color.over(text, accentStrength)
    val primary = primaryInk ?: ink(blue)
    val secondary = ink(aqua)
    val tertiary = ink(gold)
    val error = red.over(text, .38f)
    val cursor = cursorFill ?: blue.over(background, cursorAlpha)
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
