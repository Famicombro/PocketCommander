package com.famicombro.pocketcommander.ui

import android.content.res.Configuration
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.famicombro.pocketcommander.ui.theme.PocketCommanderTheme
import com.famicombro.pocketcommander.ui.theme.ThemeMode
import com.famicombro.pocketcommander.ui.theme.pocketColors
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class PocketThemeAndroidTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun toolbarCursorLeavesGapOnAllSidesInBothThemes() {
        val mode = mutableStateOf(ThemeMode.LIGHT)
        val panel = mutableStateOf(PanelId.FIRST)
        var expectedBackground = Color.Unspecified
        var expectedCursor = Color.Unspecified
        compose.setContent {
            PocketCommanderTheme(mode = mode.value, dynamicColor = false) {
                val background = MaterialTheme.colorScheme.surface
                val cursor = pocketColors.toolbarCursor
                val border = panelColor(panel.value)
                val motion = remember { PocketCursorMotion() }
                SideEffect { expectedBackground = background; expectedCursor = cursor }
                Canvas(Modifier.size(64.dp, 32.dp).testTag("panel-cursor")) {
                    drawRect(background)
                    val bounds = Rect(0f, 0f, size.width, size.height)
                    motion.draw(this, CursorPlacement(0, 1, bounds), 0L, cursor, 4.dp, stroke = 2.dp, inset = 3.dp)
                    drawPocketCursor(bounds, border, 8.dp, 1.dp)
                }
            }
        }
        for (theme in listOf(ThemeMode.LIGHT, ThemeMode.DARK)) {
            for (id in PanelId.entries) {
                compose.runOnIdle { mode.value = theme; panel.value = id }
                val pixels = compose.onNodeWithTag("panel-cursor").captureToImage().toPixelMap()
                val y = pixels.height / 2
                // Sample halfway between the 1 dp panel border and the 3 dp cursor inset.
                val gap = (pixels.width * 2f / 64f).toInt()
                assertEquals(expectedBackground, pixels[gap, y])
                assertEquals(expectedBackground, pixels[pixels.width - 1 - gap, y])
                val verticalGap = (pixels.height * 2f / 32f).toInt()
                assertEquals(expectedBackground, pixels[pixels.width / 2, verticalGap])
                assertEquals(expectedBackground, pixels[pixels.width / 2, pixels.height - 1 - verticalGap])
                val stroke = (pixels.width * 4f / 64f).toInt()
                assertEquals(expectedCursor, pixels[stroke, y])
                assertEquals(expectedBackground, pixels[pixels.width / 2, y])
            }
        }
    }

    @Test
    fun systemAndManualThemesUpdateColorsWithoutRecreatingContent() {
        val mode = mutableStateOf(ThemeMode.SYSTEM)
        val systemDark = mutableStateOf(false)
        var surface = Color.Unspecified
        var firstPanel = Color.Unspecified
        var secondPanel = Color.Unspecified
        var content: Any? = null
        compose.setContent {
            val config = Configuration(LocalConfiguration.current).apply {
                uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                    if (systemDark.value) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
            }
            CompositionLocalProvider(LocalConfiguration provides config) {
                PocketCommanderTheme(mode = mode.value, dynamicColor = false) {
                    val token = remember { Any() }
                    val background = MaterialTheme.colorScheme.surface
                    val colors = pocketColors
                    SideEffect {
                        content = token
                        surface = background
                        firstPanel = colors.firstPanel
                        secondPanel = colors.secondPanel
                    }
                }
            }
        }
        val light = compose.runOnIdle { surface }
        val original = compose.runOnIdle { content }
        compose.runOnIdle { systemDark.value = true }
        val dark = compose.runOnIdle { surface }
        assertNotEquals(light, dark)
        compose.runOnIdle { mode.value = ThemeMode.LIGHT }
        compose.runOnIdle { assertEquals(light, surface) }
        compose.runOnIdle { systemDark.value = false; mode.value = ThemeMode.DARK }
        compose.runOnIdle {
            assertEquals(dark, surface)
            assertSame(original, content)
            assertEquals(Color(0xFF2979D1), firstPanel)
            assertEquals(Color(0xFFD7474D), secondPanel)
        }
    }

    @Test
    fun preferencePersistsAcrossInstancesWithoutChangingRadius() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val original = BrowserStartupPreferences(context)
        val previous = original.themeMode
        val radius = original.panelAppearance
        try {
            for (mode in ThemeMode.entries) {
                original.themeMode = mode
                assertEquals(mode, BrowserStartupPreferences(context).themeMode)
                assertEquals(radius, BrowserStartupPreferences(context).panelAppearance)
            }
        } finally {
            original.themeMode = previous
        }
    }
}
