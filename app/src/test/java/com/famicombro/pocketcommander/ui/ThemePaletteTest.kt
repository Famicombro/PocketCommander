package com.famicombro.pocketcommander.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.famicombro.pocketcommander.ui.theme.ThemeMode
import com.famicombro.pocketcommander.ui.theme.ThemeCategory
import com.famicombro.pocketcommander.ui.theme.customPalette
import org.junit.Assert.*
import org.junit.Test

class ThemePaletteTest {
    @Test fun categoriesCoverEveryModeAndRestoreCursor() {
        val categories = ThemeCategory.entries
        val expected = listOf(
            "SYSTEM LIGHT DARK",
            "PZDT_LIGHT SOLARIZED_LIGHT GRUVBOX_LIGHT CATPPUCCIN_LATTE TOKYO_NIGHT_DAY EVERFOREST_LIGHT ONE_LIGHT",
            "PZDT_DARK DMG_01 DRACULA NORD SOLARIZED_DARK GRUVBOX_DARK CATPPUCCIN_MOCHA TOKYO_NIGHT_STORM EVERFOREST_DARK ONE_DARK"
        )
        assertEquals(expected, categories.map { category -> category.modes.joinToString(" ") { it.name } })
        for (mode in ThemeMode.entries) {
            val active = categories.single { mode in it.modes }
            assertEquals(mode, active.modes[active.initialCursor(mode)])
            categories.filterNot { it == active }.forEach { assertEquals(0, it.initialCursor(mode)) }
        }
    }

    @Test fun menuOrderAndContrast() {
        assertEquals(listOf("SYSTEM", "LIGHT", "DARK", "SOLARIZED_LIGHT", "SOLARIZED_DARK",
            "GRUVBOX_LIGHT", "GRUVBOX_DARK", "CATPPUCCIN_LATTE", "CATPPUCCIN_MOCHA",
            "TOKYO_NIGHT_DAY", "TOKYO_NIGHT_STORM", "EVERFOREST_LIGHT", "EVERFOREST_DARK",
            "ONE_LIGHT", "ONE_DARK", "DRACULA", "NORD", "PZDT_LIGHT", "PZDT_DARK", "DMG_01"), ThemeMode.entries.map { it.name })
        ThemeMode.entries.take(3).forEach { assertNull(it.customPalette()) }
        val backgrounds = listOf(0xFFFDF6E3, 0xFF002B36, 0xFFFBF1C7, 0xFF282828,
            0xFFEFF1F5, 0xFF1E1E2E, 0xFFE1E2E7, 0xFF24283B,
            0xFFFDF6E3, 0xFF2D353B, 0xFFFAFAFA, 0xFF282C34, 0xFF282A36, 0xFF2E3440, 0xFFFFF4DE, 0xFF231F23, 0xFF20251B)
        ThemeMode.entries.drop(3).forEachIndexed { index, mode ->
            val (scheme, colors) = requireNotNull(mode.customPalette())
            assertEquals(Color(backgrounds[index]), scheme.surface)
            assertEquals(mode in ThemeCategory.DARK.modes, mode.isDark(false))
            assertEquals(mode.isDark(false), mode.isDark(true))
            assertTrue(colors.firstPanel.blue > colors.firstPanel.red)
            assertTrue(colors.secondPanel.red > colors.secondPanel.blue)
            for (base in listOf(scheme.surface, scheme.surfaceContainer, colors.cursor)) {
                for (ink in listOf(scheme.onSurface, colors.secondaryText, colors.extension,
                    colors.selection, scheme.primary, scheme.error)) {
                    val a = ink.luminance() + .05f
                    val b = base.luminance() + .05f
                    val ratio = maxOf(a, b) / minOf(a, b)
                    assertTrue("$mode $ink on $base = $ratio", ratio >= 4.5f)
                }
            }
        }
    }
}
