package com.famicombro.pocketcommander.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptiveInputModeTest {
    @Test
    fun windowBoundsSubtractSystemInsetsOnceAndPreserveWindowAspectRatio() {
        val compact = measureInputWindow(560f, 420f, 24f, 48f)
        assertEquals(536f, compact.width, 0f)
        assertEquals(372f, compact.height, 0f)
        assertEquals(InputMode.FULLSCREEN, chooseInputMode(compact.width, compact.height, compact.aspectRatio))

        val split = measureInputWindow(540f, 820f, 0f, 40f)
        assertEquals(InputMode.DIALOG, chooseInputMode(split.width, split.height, split.aspectRatio))
        assertTrue(shouldPromoteInput(InputMode.DIALOG, split.height, 580f))
    }

    @Test
    fun transientZeroWindowSizeUsesSafeFullscreenWithoutInvalidAspectRatio() {
        val window = measureInputWindow(0f, 0f, 16f, 40f)
        assertEquals(InputWindow(0f, 0f, 0f), window)
        assertEquals(InputMode.FULLSCREEN, chooseInputMode(window.width, window.height, window.aspectRatio))
    }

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
