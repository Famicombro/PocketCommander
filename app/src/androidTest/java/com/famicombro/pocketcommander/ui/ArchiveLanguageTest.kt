package com.famicombro.pocketcommander.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import com.famicombro.pocketcommander.AppLanguage
import com.famicombro.pocketcommander.AppLanguageSettings
import com.famicombro.pocketcommander.R.string as Msg
import com.famicombro.pocketcommander.appText
import com.famicombro.pocketcommander.input.InputAction
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class ArchiveLanguageTest {
    @get:Rule val compose = createComposeRule()

    @Test fun archiveDialogUsesAppLanguageAcrossFormatAndLevelChanges() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        AppLanguageSettings.initialize(context)
        val original = AppLanguageSettings.current
        var edit by mutableStateOf<FileOperationDialog.Name?>(null)
        var accepted = 0
        var cancelled = 0
        compose.setContent {
            edit?.let { dialog ->
                AdaptiveInputScreen(
                    title = dialog.title, value = dialog.value, onValueChange = { dialog.value = it },
                    error = null, fieldLabel = appText(Msg.pc_name_detail),
                    confirmLabel = appText(Msg.pc_confirm), cancelLabel = appText(Msg.pc_cancel),
                    onConfirm = { accepted++ }, onCancel = { cancelled++ },
                    mode = InputMode.DIALOG, navigation = dialog.navigation,
                    options = { ArchiveOptions(dialog) }
                )
            }
        }
        fun press(action: InputAction) = compose.runOnIdle {
            val dialog = requireNotNull(edit)
            dialog.navigation.handle(action, { dialog.value }, { dialog.value = it }, { accepted++ }, { cancelled++ })
        }
        try {
            for (language in listOf(AppLanguage.RU, AppLanguage.EN)) {
                compose.runOnIdle {
                    AppLanguageSettings.select(context, language)
                    edit = FileOperationDialog.Name(PanelId.FIRST, BrowserLocation.Home, null, emptyList())
                }
                val ru = language == AppLanguage.RU
                val format = if (ru) "Формат: " else "Format: "
                val prefix = if (ru) "Сжатие: " else "Compression: "
                val levels = if (ru) listOf("Нормальное", "Максимальное", "Без сжатия", "Быстрое")
                    else listOf("Normal", "Maximum", "No compression", "Fast")
                compose.onNodeWithText(if (ru) "Создать архив" else "Create archive").assertExists()
                for (type in listOf("ZIP", "7z")) {
                    compose.onNodeWithText(format + type).assertExists()
                    assertEquals((if (ru) "Архив." else "Archive.") + type.lowercase(), edit!!.value.text)
                    for (level in levels) compose.onNodeWithText(prefix + level).performClick()
                    if (type == "ZIP") {
                        press(InputAction.MOVE_DOWN)
                        press(InputAction.OPEN)
                    }
                }
                press(InputAction.MOVE_DOWN)
                press(InputAction.PAGE_DOWN)
                compose.onNodeWithText(prefix + levels[1]).assertExists()
                press(InputAction.MOVE_DOWN)
                press(InputAction.OPEN)
                press(InputAction.BACK)
                compose.onNodeWithText(if (ru) "Подтвердить" else "Confirm").performClick()
                compose.onNodeWithText(if (ru) "Отмена" else "Cancel").performClick()
                compose.runOnIdle { edit = null }
            }
            assertEquals(4, accepted)
            assertEquals(4, cancelled)
        } finally {
            compose.runOnIdle { AppLanguageSettings.select(context, original) }
        }
    }
}
