package com.famicombro.pocketcommander.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptiveInputModeTest {
    @Test
    fun compactSquareAndFourByThreeWindowsUseFullscreen() {
        assertEquals(InputMode.FULLSCREEN, chooseInputMode(480f, 480f))
        assertEquals(InputMode.FULLSCREEN, chooseInputMode(480f, 360f))
        assertEquals(InputMode.FULLSCREEN, chooseInputMode(360f, 480f))
        assertEquals(InputMode.FULLSCREEN, chooseInputMode(560f, 372f, 4f / 3f))
    }

    @Test
    fun phonePortraitUsesDialogAndShortLandscapeUsesFullscreen() {
        assertEquals(InputMode.DIALOG, chooseInputMode(390f, 780f))
        assertEquals(InputMode.FULLSCREEN, chooseInputMode(780f, 359f))
    }

    @Test
    fun wideWindowsAndTabletsUseExpandedWhenTallEnough() {
        assertEquals(InputMode.EXPANDED, chooseInputMode(820f, 360f))
        assertEquals(InputMode.EXPANDED, chooseInputMode(1024f, 768f))
        assertEquals(InputMode.EXPANDED, chooseInputMode(768f, 1024f))
        assertEquals(InputMode.DIALOG, chooseInputMode(600f, 850f))
    }

    @Test
    fun imePromotesOnlyWhenItLeavesTooLittleRoom() {
        assertTrue(shouldPromoteInput(InputMode.DIALOG, 480f, 280f))
        assertFalse(shouldPromoteInput(InputMode.DIALOG, 480f, 260f))
        assertFalse(shouldPromoteInput(InputMode.EXPANDED, 480f, 0f))
    }
}
