package com.famicombro.pocketcommander.ui.theme

import androidx.compose.material3.ColorScheme
import com.famicombro.pocketcommander.ui.LocalFontSize
import com.famicombro.pocketcommander.ui.forFontSize
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import com.famicombro.pocketcommander.R
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext

internal enum class ThemeMode(val title: Int) {
    SYSTEM(R.string.theme_system), LIGHT(R.string.theme_light), DARK(R.string.theme_dark),
    SOLARIZED_LIGHT(R.string.theme_solarized_light),
    SOLARIZED_DARK(R.string.theme_solarized_dark),
    GRUVBOX_LIGHT(R.string.theme_gruvbox_light),
    GRUVBOX_DARK(R.string.theme_gruvbox_dark),
    CATPPUCCIN_LATTE(R.string.theme_catppuccin_latte),
    CATPPUCCIN_MOCHA(R.string.theme_catppuccin_mocha),
    TOKYO_NIGHT_DAY(R.string.theme_tokyo_night_day),
    TOKYO_NIGHT_STORM(R.string.theme_tokyo_night_storm),
    EVERFOREST_LIGHT(R.string.theme_everforest_light),
    EVERFOREST_DARK(R.string.theme_everforest_dark),
    ONE_LIGHT(R.string.theme_one_light),
    ONE_DARK(R.string.theme_one_dark),
    DRACULA(R.string.family_dracula),
    NORD(R.string.family_nord),
    PZDT_LIGHT(R.string.theme_pzdt_light),
    PZDT_DARK(R.string.theme_pzdt_dark),
    DMG_01(R.string.theme_dmg_01);

    fun isDark(systemDark: Boolean): Boolean = when (this) {
        SYSTEM -> systemDark
        LIGHT, SOLARIZED_LIGHT, GRUVBOX_LIGHT, CATPPUCCIN_LATTE, TOKYO_NIGHT_DAY,
        EVERFOREST_LIGHT, ONE_LIGHT, PZDT_LIGHT -> false
        DARK, SOLARIZED_DARK, GRUVBOX_DARK, CATPPUCCIN_MOCHA, TOKYO_NIGHT_STORM,
        EVERFOREST_DARK, ONE_DARK, DRACULA, NORD, PZDT_DARK, DMG_01 -> true
    }
}

internal enum class ThemeCategory(val title: Int, val modes: List<ThemeMode>) {
    STANDARD(R.string.theme_standard, listOf(ThemeMode.SYSTEM, ThemeMode.LIGHT, ThemeMode.DARK)),
    LIGHT(R.string.theme_lights, listOf(
        ThemeMode.PZDT_LIGHT, ThemeMode.SOLARIZED_LIGHT, ThemeMode.GRUVBOX_LIGHT, ThemeMode.CATPPUCCIN_LATTE,
        ThemeMode.TOKYO_NIGHT_DAY, ThemeMode.EVERFOREST_LIGHT, ThemeMode.ONE_LIGHT
    )),
    DARK(R.string.theme_darks, listOf(
        ThemeMode.PZDT_DARK, ThemeMode.DMG_01, ThemeMode.DRACULA, ThemeMode.NORD, ThemeMode.SOLARIZED_DARK, ThemeMode.GRUVBOX_DARK,
        ThemeMode.CATPPUCCIN_MOCHA, ThemeMode.TOKYO_NIGHT_STORM, ThemeMode.EVERFOREST_DARK, ThemeMode.ONE_DARK
    ));

    fun initialCursor(mode: ThemeMode) = modes.indexOf(mode).coerceAtLeast(0)
}

internal val DefaultFirstPanel = Color(0xFF2979D1)
internal val DefaultSecondPanel = Color(0xFFD7474D)

@Immutable
internal data class PocketColors(
    val firstPanel: Color = DefaultFirstPanel,
    val secondPanel: Color = DefaultSecondPanel,
    val cursor: Color,
    val onCursor: Color,
    val toolbarCursor: Color,
    val selection: Color,
    val fileIcon: Color,
    val fileName: Color,
    val extension: Color,
    val secondaryText: Color,
    val divider: Color,
    val detectedBackground: Color = Color(0xFFD9F4DF),
    val detectedText: Color = Color(0xFF175A34)
) {
    companion object {
        fun from(scheme: ColorScheme) = PocketColors(
            cursor = scheme.secondaryContainer,
            onCursor = scheme.onSecondaryContainer,
            toolbarCursor = scheme.primary,
            selection = scheme.primary,
            fileIcon = scheme.onSurfaceVariant,
            fileName = scheme.onSurface,
            extension = scheme.primary,
            secondaryText = scheme.onSurfaceVariant,
            divider = scheme.outlineVariant
        )
    }
}

private val LocalPocketColors = compositionLocalOf<PocketColors?> { null }
internal val LocalImportedTheme = compositionLocalOf<ImportedTheme?> { null }
internal val LocalThemeMode = compositionLocalOf { ThemeMode.SYSTEM }

internal val pocketColors: PocketColors
    @Composable get() = LocalPocketColors.current ?: PocketColors.from(MaterialTheme.colorScheme)

internal val DarkColorScheme = darkColorScheme(
    primary = Purple80,
    secondary = PurpleGrey80,
    tertiary = Pink80
)

internal val LightColorScheme = lightColorScheme(
    primary = Purple40,
    secondary = PurpleGrey40,
    tertiary = Pink40

    /* Other default colors to override
    background = Color(0xFFFFFBFE),
    surface = Color(0xFFFFFBFE),
    onPrimary = Color.White,
    onSecondary = Color.White,
    onTertiary = Color.White,
    onBackground = Color(0xFF1C1B1F),
    onSurface = Color(0xFF1C1B1F),
    */
)

@Composable
internal fun PocketCommanderTheme(
    mode: ThemeMode = ThemeMode.SYSTEM,
    darkTheme: Boolean = mode.isDark(isSystemInDarkTheme()),
    // Dynamic color is available on Android 12+
    dynamicColor: Boolean = true,
    imported: ImportedTheme? = LocalImportedTheme.current,
    content: @Composable () -> Unit
) {
    val palette = remember(mode) { mode.customPalette() }
    val colorScheme = imported?.scheme ?: palette?.first ?: when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }

        darkTheme -> DarkColorScheme
        else -> LightColorScheme
    }

    val colors = imported?.pocket ?: palette?.second ?: remember(colorScheme) { PocketColors.from(colorScheme) }
    CompositionLocalProvider(LocalPocketColors provides colors, LocalThemeMode provides mode,
        LocalImportedTheme provides imported) {
        val size = LocalFontSize.current
        val typography = remember(size) { Typography.forFontSize(size) }
        MaterialTheme(colorScheme = colorScheme, typography = typography, content = content)
    }
}