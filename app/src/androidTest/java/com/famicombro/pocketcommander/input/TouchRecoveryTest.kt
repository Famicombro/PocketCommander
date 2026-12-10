package com.famicombro.pocketcommander.input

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
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TouchRecoveryTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun touchCanReachResetAndCancelWithoutModifyingProfiles() {
        val later = compose.activity.getString(R.string.first_access_later)
        if (compose.onAllNodesWithText(later).fetchSemanticsNodes().isNotEmpty()) {
            compose.onNodeWithText(later).performClick()
        }
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.browser_settings)).performClick()
        val reset = compose.activity.getString(R.string.input_reset)
        compose.onNodeWithText(reset).assertDoesNotExist()
        compose.onNodeWithText(compose.activity.getString(R.string.input_settings)).performClick()
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(reset))
        compose.onNodeWithText(reset).performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.input_reset_all)).performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.input_reset_all_confirm)).assertExists()
        compose.onNodeWithText(compose.activity.getString(android.R.string.cancel)).performClick()
        compose.onNodeWithText(reset).assertExists()
    }
}
