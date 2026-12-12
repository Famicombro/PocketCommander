package com.famicombro.pocketcommander.ui

import com.famicombro.pocketcommander.model.DocumentResource
import com.famicombro.pocketcommander.model.FileItem
import com.famicombro.pocketcommander.model.LocalResource
import org.junit.Assert.*
import org.junit.Test

class SearchResultPanelTest {
    private val root = BrowserLocation.Private()
    private val nested = root.copy(segments = listOf("folder"))

    @Test
    fun holdSelectsAndDeselectsAcrossDirectoriesAndPages() {
        val results = SearchSession.Results(PanelId.FIRST, root, "test", true)
        val files = listOf(match("a", root), match("b", nested), match("c", root), match("d", nested))
        results.matches.addAll(files)
        results.beginSelectionHold()
        results.move(2)
        results.endSelectionHold()
        assertEquals(files.take(3).map { it.id }.toSet(), results.selectedIds)
        results.move(1)
        assertEquals(files.take(3), results.targets())
        results.pointTo(files[2])
        results.beginSelectionHold()
        results.move(-1)
        results.endSelectionHold()
        assertEquals(listOf(files[0]), results.targets())
    }

    @Test
    fun refreshKeepsCursorOrItsNextSurvivorAndTracksRenamedSelection() {
        val results = SearchSession.Results(PanelId.SECOND, root, "test", true)
        val first = match("a", root)
        val removed = match("b", nested)
        val last = match("c", nested)
        results.matches.addAll(listOf(first, removed, last))
        results.selectAll()
        results.pointTo(removed)
        val renamed = match("new-c", nested)
        results.replaceMatches(listOf(renamed, first), last.id to renamed.id)
        assertEquals(renamed, results.matches[results.cursor])
        assertEquals(setOf(first.id, renamed.id), results.selectedIds)
    }

    @Test
    fun groupingDropsDescendantsButRetainsIndependentParentsAndSameNamedFiles() {
        val parent = match("folder", root, directory = true)
        val child = match("same.txt", nested)
        val deep = match("deep.txt", nested.copy(segments = listOf("folder", "sub")))
        val independent = match("same.txt", root.copy(segments = listOf("other")))
        assertEquals(listOf(independent.source(), parent.source()),
            listOf(child, deep, independent, parent, child).map { it.source() }.withoutSelectedDescendants())
    }

    @Test
    fun safGroupingUsesDocumentIdentityEvenIfAnAncestorLabelDiffers() {
        val tree = BrowserLocation.Saf("content://test/tree/root", "root")
        val parent = SearchMatch(FileItem(DocumentResource("directory", "folder", true, null, null, null, "dir")), tree)
        val path = tree.copy(folders = listOf(SafFolder("dir", "older label")))
        val child = SearchMatch(FileItem(DocumentResource("file", "child", false, null, null, null, "file")), path)
        assertEquals(listOf(parent.source()), listOf(child.source(), parent.source()).withoutSelectedDescendants())
    }

    @Test
    fun virtualMenuOffersGoToFolderOnlyForOneAndNeverOffersWriteIntoResults() {
        val single = ContextMenuState(ContextSubject.Item("file"), searchResults = true, canGoToFolder = true,
            access = ContextAccess(delete = true, quick = true))
        assertTrue(single.available(ContextCommand.GO_TO_FOLDER))
        assertFalse(single.copy(canGoToFolder = false).available(ContextCommand.GO_TO_FOLDER))
        assertFalse(ContextMenuState(ContextSubject.Item("file")).available(ContextCommand.GO_TO_FOLDER))
        assertFalse(ContextCommand.PASTE in single.commands)
        assertFalse(ContextCommand.CREATE_FOLDER in single.commands)
        assertFalse(single.available(ContextCommand.PASTE))
        assertFalse(single.available(ContextCommand.CREATE_FOLDER))
        assertEquals(ContextInvocation(ContextCommand.MOVE, quick = true),
            single.choose(ContextCommand.MOVE, quick = true).invocation)
    }

    private fun match(name: String, parent: BrowserLocation.Private, directory: Boolean = false): SearchMatch {
        val id = (parent.segments + name).joinToString("/")
        return SearchMatch(FileItem(LocalResource(id, name, directory, null, null, null)), parent)
    }
}
