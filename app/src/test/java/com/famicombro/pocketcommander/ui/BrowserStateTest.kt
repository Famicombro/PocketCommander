package com.famicombro.pocketcommander.ui

import com.famicombro.pocketcommander.filesystem.SharedVolume
import com.famicombro.pocketcommander.filesystem.resolveWithinRoot
import com.famicombro.pocketcommander.model.DocumentResource
import com.famicombro.pocketcommander.model.FileItem
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Assume.assumeNoException
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BrowserStateTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun cursorAndSelectionLeaveChromeAndOtherPanelUnchanged() {
        val initial = BrowserState()
        val first = initial.first.copy(cursorId = "file:test", selectedIds = setOf("test"))
        val changed = initial.withPanel(PanelId.FIRST, first)
        assertEquals(BrowserChrome.from(initial), BrowserChrome.from(changed))
        assertSame(initial.second, changed.second)
        assertNotEquals(BrowserChrome.from(initial), BrowserChrome.from(changed.copy(active = PanelId.SECOND)))
        assertNotEquals(BrowserChrome.from(initial), BrowserChrome.from(changed.copy(showHiddenFiles = true)))
        val sorted = first.copy(sort = first.sort.copy(key = SortKey.SIZE))
        assertNotEquals(BrowserChrome.from(initial), BrowserChrome.from(changed.withPanel(PanelId.FIRST, sorted)))
    }

    @Test
    fun historyIsLimitedToFiftyVisitsAndDoesNotDuplicateCurrentDirectory() {
        fun folder(index: Int) = BrowserLocation.Private(listOf(index.toString()))
        var state = (0..60).fold(PanelState()) { panel, index -> panel.navigate(folder(index)) }
        assertSame(state, state.navigate(folder(60)))
        repeat(49) { state = requireNotNull(state.stepHistory(forward = false)) }
        assertEquals(folder(11), state.location)
        assertNull(state.stepHistory(forward = false))
        repeat(49) { state = requireNotNull(state.stepHistory(forward = true)) }
        assertEquals(folder(60), state.location)
        assertNull(state.stepHistory(forward = true))
    }

    @Test
    fun renamingUpdatesDirectoryAndAnchorsInForwardHistory() {
        val parent = BrowserLocation.Private()
        val old = parent.copy(segments = listOf("old"))
        val new = parent.copy(segments = listOf("new"))
        val anchor = "file:old"
        val future = BrowserVisit(parent, ListPosition(anchor, 3), anchor)
        val state = PanelState(visit = BrowserVisit(parent), forwardHistory = listOf(BrowserVisit(old), future))
            .remapAfterRename(parent, "old", "new", mapOf(old to new))
        val first = requireNotNull(state.stepHistory(forward = true))
        assertEquals(new, first.location)
        val second = requireNotNull(first.stepHistory(forward = true))
        assertEquals("file:new", second.cursorId)
        assertEquals(ListPosition("file:new", 3), second.visit?.position)
    }

    @Test
    fun parentAndHistoryAreIndependentAndRestorePosition() {
        val root = BrowserLocation.Private()
        val parent = root.copy(segments = listOf("parent"))
        val child = parent.copy(segments = listOf("parent", "child"))
        val position = ListPosition("file:previous", 17)
        val state = PanelState(visit = BrowserVisit(root, position))
            .navigate(parent)
            .navigate(child)
            .navigate(root)
        assertNull(state.location?.parent())
        assertEquals(child, state.goBack()?.location)
        assertEquals(parent, child.parent())
        assertEquals(position, state.visit?.position)
    }

    @Test
    fun sharedAndSafRootsReturnToHomeWithoutWalkingAboveTheirTree() {
        val root = SharedVolume(temporary.newFolder(), "SD", false, false)
        assertEquals(BrowserLocation.Home, BrowserLocation.Shared(root).parent())
        val tree = BrowserLocation.Saf("content://example/tree/encoded", "opaque/root")
        val item = FileItem(DocumentResource("content://example/document/id", "Games", true, null, null, null, "opaque:child/1"))
        val folder = tree.child(item) as BrowserLocation.Saf
        assertEquals("opaque:child/1", folder.documentId)
        assertEquals(tree.treeUri, folder.treeUri)
        assertEquals(tree, folder.parent())
        assertEquals(BrowserLocation.Home, tree.parent())
        assertNull(BrowserLocation.Home.parent())
        assertNull(folder.child(item))
    }

    @Test
    fun directPathRejectsTraversalAndSiblingPrefixes() {
        val root = temporary.newFolder("disk")
        val child = root.resolve("Games").apply { mkdir() }
        temporary.newFolder("disk-backup")
        assertEquals(child.canonicalFile, resolveWithinRoot(root, listOf("Games")))
        assertThrows(SecurityException::class.java) {
            resolveWithinRoot(root, listOf("..", "disk-backup"))
        }
        assertThrows(SecurityException::class.java) {
            resolveWithinRoot(root, listOf("Games${java.io.File.separator}outside"))
        }
    }

    @Test
    fun directPathRejectsLinkToSiblingWithSharedPrefix() {
        val root = temporary.newFolder("disk")
        val outside = temporary.newFolder("disk-other")
        try {
            Files.createSymbolicLink(root.resolve("escape").toPath(), outside.toPath())
        } catch (e: IOException) {
            assumeNoException(e)
        } catch (e: UnsupportedOperationException) {
            assumeNoException(e)
        } catch (e: SecurityException) {
            assumeNoException(e)
        }
        assertThrows(SecurityException::class.java) { resolveWithinRoot(root, listOf("escape")) }
    }

    @Test
    fun displayModeUsesTheAvailableWindow() {
        assertFalse(showTwoPanels(DisplayMode.AUTO, 540f, 500f))
        assertFalse(showTwoPanels(DisplayMode.AUTO, 800f, 800f))
        assertTrue(showTwoPanels(DisplayMode.AUTO, 800f, 500f))
        assertTrue(showTwoPanels(DisplayMode.DUAL, 800f, 800f))
        assertFalse(showTwoPanels(DisplayMode.DUAL, 647f, 500f))
        assertFalse(showTwoPanels(DisplayMode.SINGLE, 1200f, 500f))
    }
}
