package com.famicombro.pocketcommander.ui

import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test

class PocketScrollIndicatorTest {
    @Test
    fun edgesUseActualScrollAvailabilityAndMiddleUsesRelativePosition() {
        assertEquals(ScrollThumb(0f, 20f), scrollThumb(1_000, 200, 80, 100f, 10f, false, true))
        assertEquals(ScrollThumb(40f, 20f), scrollThumb(1_000, 200, 400, 100f, 10f, true, true))
        assertEquals(ScrollThumb(80f, 20f), scrollThumb(1_000, 200, 720, 100f, 10f, true, false))
    }

    @Test
    fun clippedPixelsOfMeasuredRowsDoNotCreateAScrollbarAtEitherEdge() {
        assertFalse(layout(1, 0, 0, 135).hasMeaningfulScroll(16))
        assertTrue(layout(1, 0, 0, 240).hasMeaningfulScroll(16))
        assertFalse(layout(3, 0, 0, 42, 60, 33).hasMeaningfulScroll(16))
        assertFalse(layout(3, 0, -7, 42, 60, 33).hasMeaningfulScroll(16))
        assertTrue(layout(3, 0, 0, 42, 60, 72).hasMeaningfulScroll(16))
    }

    @Test
    fun longListsKeepTheIndicatorWhenEarlierOrLaterRowsAreOutsideTheViewport() {
        assertTrue(layout(50_000, 0, 0, 42, 60, 33).hasMeaningfulScroll(16))
        assertTrue(layout(50_000, 24_000, -7, 42, 60, 33).hasMeaningfulScroll(16))
        assertTrue(layout(50_000, 49_997, -7, 42, 60, 33).hasMeaningfulScroll(16))
    }

    @Test
    fun unknownAndFittingContentHaveNoThumbAndLargeListsKeepAMinimumSize() {
        assertNull(scrollThumb(Int.MAX_VALUE, 200, 0, 100f, 10f, false, true))
        assertNull(scrollThumb(200, 200, 0, 100f, 10f, false, false))
        assertEquals(ScrollThumb(0f, 8f), scrollThumb(50_000, 200, 0, 8f, 10f, false, true))
    }

    private fun layout(count: Int, firstIndex: Int, firstOffset: Int, vararg sizes: Int) = object : LazyListLayoutInfo {
        override val viewportStartOffset = 0
        override val viewportEndOffset = 128
        override val totalItemsCount = count
        override val visibleItemsInfo = sizes.mapIndexed { position, rowSize ->
            object : LazyListItemInfo {
                override val index = firstIndex + position
                override val key = index
                override val offset = firstOffset + sizes.take(position).sum()
                override val size = rowSize
            }
        }
    }
}
