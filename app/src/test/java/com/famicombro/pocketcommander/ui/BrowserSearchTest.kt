package com.famicombro.pocketcommander.ui

import androidx.compose.ui.text.input.TextFieldValue
import com.famicombro.pocketcommander.filesystem.SharedAccessStatus
import com.famicombro.pocketcommander.filesystem.resolveWithinRoot
import com.famicombro.pocketcommander.model.DocumentResource
import com.famicombro.pocketcommander.model.FileItem
import com.famicombro.pocketcommander.model.LocalResource
import java.nio.file.Files
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BrowserSearchTest {
    @get:Rule val temporary = TemporaryFolder()
    private val root = BrowserLocation.Private()
    private val nested = root.copy(segments = listOf("Games"))

    @Test
    fun localSearchMatchesNamesAndExtensionsAndReportsUnreadableFolders() = runBlocking {
        val archive = local("game.ZIP")
        val folderMatch = local("ZIP archive", true)
        val reads = mutableListOf<BrowserLocation>()
        suspend fun read(location: BrowserLocation): Result<List<FileItem>> {
            reads.add(location)
            return when (location) {
                root -> Result.success(listOf(local("Games", true), folderMatch, archive))
                nested -> Result.success(listOf(local("nested.zip"), local("readme.txt")))
                else -> Result.failure(SecurityException())
            }
        }
        val shallow = searchFiles(root, " .zip ", false, ::read).toList().flatMap { it.matches }
        assertEquals(listOf(SearchMatch(archive, root)), shallow)
        assertEquals(listOf(root), reads)
        val recursive = searchFiles(root, "zip", true, ::read).toList()
        assertEquals(setOf("game.ZIP", "ZIP archive", "nested.zip"), recursive.flatMap { it.matches }.map { it.item.name }.toSet())
        assertEquals(nested, recursive.flatMap { it.matches }.single { it.item.name == "nested.zip" }.parent)
        assertEquals(1, recursive.last().unreadable)
        assertEquals(listOf(archive.name), searchFiles(root, "*.Zip", false) {
            Result.success(listOf(archive, local("folder.zip", true), local("backup.zip.txt")))
        }.toList().flatMap { batch -> batch.matches.map { it.item.name } })
    }

    @Test
    fun safTraversalSkipsRepeatedDirectoryIdsAndCycles() = runBlocking {
        val start = BrowserLocation.Saf("content://test/tree/root", "root")
        val calls = mutableListOf<String>()
        val updates = searchFiles(start, ".pdf", true) { location ->
            val id = (location as BrowserLocation.Saf).documentId
            calls.add(id)
            Result.success(when (id) {
                "root" -> listOf(document("sub", "Docs", true), document("sub", "Alias", true))
                else -> listOf(document("sub", "loop", true), document("root", "parent", true), document("file", "BOOK.PDF"))
            })
        }.toList()
        assertEquals(listOf("root", "sub"), calls)
        val result = updates.flatMap { it.matches }.single()
        assertEquals("BOOK.PDF", result.item.name)
        assertEquals("sub", (result.parent as BrowserLocation.Saf).documentId)
    }

    @Test
    fun cancellationIsNotReportedAsAnUnreadableDirectory() = runBlocking {
        val result = runCatching {
            searchFiles(root, "test", true) { Result.failure(CancellationException()) }.toList()
        }
        assertTrue(result.exceptionOrNull() is CancellationException)
    }

    @Test
    fun cancellingKeepsBothPanelsAndOpeningResultMovesOnlyTheSearchPanel() = runBlocking {
        val match = local("match.zip")
        val firstRead = CompletableDeferred<Unit>()
        val cancelRead = CompletableDeferred<Unit>()
        var blocking = true
        val browser = BrowserViewModel(
            readDirectory = { Result.success(if (it == nested) listOf(match) else listOf(local("Games", true))) },
            readSearchDirectory = {
                if (blocking) {
                    firstRead.complete(Unit)
                    cancelRead.await()
                }
                Result.success(if (it == root) listOf(local("Games", true)) else listOf(match))
            },
            discoverVolumes = { emptyList() },
            checkAccess = { SharedAccessStatus.LEGACY_UNAVAILABLE },
            hasSafAccess = { true },
            testScope = this
        )
        browser.navigate(PanelId.FIRST, root)
        browser.navigate(PanelId.SECOND, root.copy(segments = listOf("Other")))
        val original = withTimeout(3_000) {
            browser.state.first { it.first.status == ReadStatus.READY && it.second.status == ReadStatus.READY }
        }
        browser.openSearch()
        val draft = browser.search.session as SearchSession.Draft
        draft.value = TextFieldValue("zip")
        draft.recursive = true
        browser.submitSearch(draft)
        withTimeout(3_000) { firstRead.await() }
        browser.search.close()
        assertEquals(original, browser.state.value)

        blocking = false
        browser.openSearch()
        val next = browser.search.session as SearchSession.Draft
        next.value = TextFieldValue("zip")
        next.recursive = true
        browser.submitSearch(next)
        awaitSearchResult(browser, match)
        val opened = withTimeout(3_000) { browser.state.first { it.first.status == ReadStatus.READY } }
        assertEquals(nested, opened.first.location)
        assertEquals(PanelEntry.File(match).id, opened.first.cursorId)
        assertEquals(setOf(match.resource.id), opened.first.selectedIds)
        assertEquals(original.second, opened.second)
    }

    private suspend fun awaitSearchResult(browser: BrowserViewModel, match: FileItem) {
        val results = browser.search.session as SearchSession.Results
        withTimeout(3_000) { while (results.matches.isEmpty()) yield() }
        assertEquals(SearchMatch(match, nested), results.matches.single())
        browser.openSearchMatch(results, results.matches.single())
    }

    @Test
    fun strictLocalPathsRejectLinksEvenWhenTheyLeadInsideTheRoot() {
        val directory = temporary.root.toPath().toRealPath()
        val child = Files.createDirectory(directory.resolve("child"))
        val link = runCatching { Files.createSymbolicLink(directory.resolve("link"), child) }
        org.junit.Assume.assumeNoException(link.exceptionOrNull())
        assertEquals(child, resolveWithinRoot(directory.toFile(), listOf("child"), followLinks = false).toPath())
        assertTrue(runCatching {
            resolveWithinRoot(directory.toFile(), listOf("link"), followLinks = false)
        }.exceptionOrNull() is SecurityException)
    }

    private fun local(name: String, directory: Boolean = false) =
        FileItem(LocalResource(name, name, directory, null, null, null))

    private fun document(id: String, name: String, directory: Boolean = false) =
        FileItem(DocumentResource(id, name, directory, null, null, null, id))
}
