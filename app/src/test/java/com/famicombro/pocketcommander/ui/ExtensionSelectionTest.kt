package com.famicombro.pocketcommander.ui

import com.famicombro.pocketcommander.filesystem.SharedAccessStatus
import com.famicombro.pocketcommander.model.DocumentResource
import com.famicombro.pocketcommander.model.FileItem
import com.famicombro.pocketcommander.model.LocalResource
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class ExtensionSelectionTest {
    @Test
    fun selectionMatchesOnlyFilesInCurrentFolderAndKeepsCursorAndOtherPanel() = runBlocking {
        for (root in listOf(BrowserLocation.Private(), BrowserLocation.Saf("content://test/tree/root", "root"))) {
            fun item(name: String, directory: Boolean = false): FileItem =
                FileItem(if (root is BrowserLocation.Saf)
                    DocumentResource(name, name, directory, null, null, null, name)
                else LocalResource(name, name, directory, null, null, null))
            val items = listOf(item("game.zip"), item("save.ZIP"), item("pack.zip", true), item("readme"), item(".zip"))
            val browser = BrowserViewModel(
                readDirectory = { Result.success(items) },
                discoverVolumes = { emptyList() },
                checkAccess = { SharedAccessStatus.PERMISSION_REQUIRED },
                hasSafAccess = { true },
                testScope = this
            )
            val first = PanelId.FIRST
            val second = PanelId.SECOND
            browser.navigate(first, root)
            browser.navigate(second, BrowserLocation.Home)
            yield()
            val anchor = PanelEntry.File(items.first()).id
            browser.setCursor(first, anchor)
            browser.toggleSelection(first, PanelEntry.File(items[3]))
            browser.setCursor(first, anchor)
            val visit = browser.state.value.first.visit
            val opposite = browser.state.value.second
            assertTrue(browser.selectByExtension(first, "game.zip"))
            assertFalse(browser.selectByExtension(first, "pack.zip"))
            assertFalse(browser.selectByExtension(first, "readme"))
            assertFalse(browser.selectByExtension(first, ".zip"))
            assertFalse(browser.selectByExtension(second, "game.zip"))
            val selected = browser.state.value.first
            assertEquals(setOf("game.zip", "save.ZIP"), selected.selectedIds)
            assertEquals(anchor, selected.cursorId)
            assertEquals(visit, selected.visit)
            assertEquals(opposite, browser.state.value.second)
        }
    }
}
