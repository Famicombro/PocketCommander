package com.famicombro.pocketcommander.ui

import com.famicombro.pocketcommander.R.string as Msg
import com.famicombro.pocketcommander.appText
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextReplacement
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class AdaptiveInputScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun imeDoneValidatesAndOnlySubmitsOnce() {
        val submitted = mutableListOf<String>()
        compose.setContent {
            AdaptiveInputScreen(
                title = "Имя файла",
                validation = { if (it.isBlank()) "Введите имя" else null },
                onConfirm = { submitted.add(it) },
                onCancel = {},
                mode = InputMode.DIALOG
            )
        }
        val field = compose.onNode(hasSetTextAction()).assertIsFocused()
        field.performImeAction()
        compose.onNodeWithText("Введите имя").assertExists()
        field.performTextReplacement("sample.txt")
        field.performImeAction()
        compose.onNodeWithText("OK").assertIsNotEnabled()
        compose.runOnIdle { assertEquals(listOf("sample.txt"), submitted) }
    }

    @Test
    fun draftSurvivesPresentationChangeAndSavedStateRestoration() {
        var mode by mutableStateOf(InputMode.FULLSCREEN)
        val restoration = StateRestorationTester(compose)
        var submitted: String? = null
        restoration.setContent {
            AdaptiveInputScreen(title = "Имя файла", initialValue = "initial.txt",
                onConfirm = { submitted = it }, onCancel = {}, mode = mode)
        }
        compose.onNode(hasSetTextAction()).performTextReplacement("edited.txt")
        compose.runOnIdle { mode = InputMode.EXPANDED }
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("OK").performClick()
        compose.runOnIdle { assertEquals("edited.txt", submitted) }
    }

    @Test
    fun fullscreenBackCancelsWithoutSubmitting() {
        var cancellations = 0
        var submissions = 0
        compose.setContent {
            AdaptiveInputScreen(title = "Имя файла", initialValue = "sample.txt",
                onConfirm = { submissions++ }, onCancel = { cancellations++ }, mode = InputMode.FULLSCREEN)
        }
        compose.onNodeWithText(appText(Msg.pc_back)).performClick()
        compose.runOnIdle {
            assertEquals(1, cancellations)
            assertEquals(0, submissions)
        }
    }
}
