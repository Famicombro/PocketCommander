package com.famicombro.pocketcommander.ui

import org.junit.Assert.*
import org.junit.Test

class ControllerPlaygroundTest {
    @Test
    fun syntheticBrowserHasDirectoriesLongListsAndAnEmptyFolder() {
        val root = BrowserLocation.Private()
        val items = practiceDirectory(root).getOrThrow()
        assertTrue(items.size > 30)
        assertTrue(items.any { it.isDirectory })
        val empty = items.single { it.resource.id.endsWith("/EMPTY") }
        assertTrue(practiceDirectory(root.copy(segments = listOf(empty.resource.id.substringAfterLast('/')))).getOrThrow().isEmpty())
    }

    @Test
    fun syntheticSourceRejectsExternalLocations() {
        assertTrue(practiceDirectory(BrowserLocation.Volumes).isFailure)
        assertTrue(practiceDirectory(BrowserLocation.Saf("content://example", "root")).isFailure)
    }
}
