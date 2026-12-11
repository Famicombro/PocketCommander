package com.famicombro.pocketcommander.input

import android.content.ClipboardManager
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.famicombro.pocketcommander.MainActivity
import com.famicombro.pocketcommander.R
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.assertTrue
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TouchRecoveryTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun touchCanReachTheUnifiedSettingsAndExitDiagnostics() {
        openSettings()
        val reset = compose.activity.getString(R.string.input_reset)
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(reset))
        compose.onNodeWithText(reset).assertExists()
        openDiagnostics()
        compose.onNodeWithText("Трассировка ввода").assertDoesNotExist()
        compose.onNodeWithText(compose.activity.getString(R.string.input_diagnostic_exit)).performClick()
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(reset))
        compose.onNodeWithText(reset).assertExists()
    }

    @Test
    fun diagnosticsCaptureAndCopyWithoutDispatchAndRetainBothBackRoutes() {
        openSettings()
        openDiagnostics()
        for (code in listOf(KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BUTTON_SELECT)) {
            send(code, true)
            send(code, false)
            assertDiagnosticVisible()
        }
        compose.onNodeWithText(compose.activity.getString(R.string.input_copy)).performClick()
        compose.runOnIdle {
            val clipboard = compose.activity.getSystemService(ClipboardManager::class.java)
            val text = clipboard?.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
            assertTrue(text.contains("KEYCODE_BUTTON_A"))
            assertTrue(text.contains("KEYCODE_BUTTON_B"))
        }
        send(KeyEvent.KEYCODE_BUTTON_START, true)
        send(KeyEvent.KEYCODE_BUTTON_SELECT, true)
        send(KeyEvent.KEYCODE_BUTTON_START, false)
        assertDiagnosticVisible()
        send(KeyEvent.KEYCODE_BUTTON_SELECT, false)
        compose.onNodeWithText(compose.activity.getString(R.string.input_settings)).assertExists()

        openDiagnostics()
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithText(compose.activity.getString(R.string.input_settings)).assertExists()
    }

    private fun assertDiagnosticVisible() {
        compose.onNodeWithText(compose.activity.getString(R.string.input_diagnostic_exit_hint)).assertExists()
    }

    private fun send(code: Int, down: Boolean) = compose.runOnIdle {
        val now = SystemClock.uptimeMillis()
        assertTrue(compose.activity.window.callback.dispatchKeyEvent(KeyEvent(now, now,
            if (down) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP, code, 0, 0,
            KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_GAMEPAD)))
    }

    private fun openSettings() {
        val later = compose.activity.getString(R.string.first_access_later)
        if (compose.onAllNodesWithText(later, substring = true).fetchSemanticsNodes().isNotEmpty()) {
            compose.onNodeWithText(later, substring = true).performClick()
        }
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.browser_settings)).performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.input_reset)).assertDoesNotExist()
        compose.onNodeWithText(compose.activity.getString(R.string.input_settings)).performClick()
        compose.onNodeWithText("Профили контроллеров").assertDoesNotExist()
    }

    private fun openDiagnostics() {
        val diagnostics = compose.activity.getString(R.string.input_diagnostics)
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(diagnostics))
        compose.onNodeWithText(diagnostics).performClick()
        assertDiagnosticVisible()
    }
}
