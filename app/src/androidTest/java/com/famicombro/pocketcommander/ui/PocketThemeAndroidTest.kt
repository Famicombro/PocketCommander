package com.famicombro.pocketcommander.ui

import android.content.res.Configuration
import androidx.compose.material3.MaterialTheme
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
