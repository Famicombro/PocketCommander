package com.famicombro.pocketcommander.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class ConfirmationContentTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun bothTouchActionsAreAvailableInCompactScrollableContent() {
        val actions = mutableListOf<String>()
        compose.setContent {
            MaterialTheme {
                Column(Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState())) {
                    ConfirmationContent("Поменять назначения?", "Поменять", "Отмена (B)", false,
                        onConfirm = { actions += "confirm" }, onCancel = { actions += "cancel" },
                        revealFocused = true) {
                        Text("Кнопка ↓ уже используется.")
                        Text("Новые назначения:")
                        Text("↓ — Курсор вверх")
                        Text("↑ — Курсор вниз")
                    }
                }
            }
        }
        compose.onNodeWithText("Отмена (B)").performScrollTo().performTouchInput { click() }
        compose.onNodeWithText("Поменять").performScrollTo().performTouchInput { click() }
        compose.runOnIdle { assertEquals(listOf("cancel", "confirm"), actions) }
    }
}
