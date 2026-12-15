package com.famicombro.pocketcommander.ui

import com.famicombro.pocketcommander.filesystem.SharedAccessStatus
import com.famicombro.pocketcommander.model.DocumentResource
import com.famicombro.pocketcommander.model.FileItem
import com.famicombro.pocketcommander.model.LocalResource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class PanelSortTest {
    @Test
    fun namesCompareNumbersWithoutIntegerLimitsAndIgnoreCase() {
        val short = file("File2-part2")
        val samePrefix = file("file2-Part10")
        val largest = file("file999999999999999999999")
        val names = listOf(largest, file("File10"), samePrefix, file("file1"), short)
        assertEquals(listOf("file1", short.name, samePrefix.name, "File10", largest.name), PanelSort().order(names).names())
        assertEquals(listOf(largest.name, "File10", samePrefix.name, short.name, "file1"),
            PanelSort(ascending = false).order(names).names())
        assertEquals(listOf("log0002-x", "log2-y"),
            PanelSort().order(listOf(file("log2-y"), file("log0002-x"))).names())
    }

    @Test
    fun foldersFirstIsIndependentOfDirectionAndParentRemainsFirst() {
        val files = listOf(file("Z"), file("a.folder", directory = true), file("B"), file("c.folder", directory = true))
        val sorted = PanelSort(ascending = false).order(files)
        assertEquals(listOf("c.folder", "a.folder", "Z", "B"), sorted.names())
        assertEquals(listOf("Z", "c.folder", "B", "a.folder"),
            PanelSort(ascending = false, foldersFirst = false).order(files).names())
        val panel = PanelState(visit = BrowserVisit(BrowserLocation.Private(listOf("child"))),
            status = ReadStatus.READY, files = sorted)
        assertEquals(PanelEntry.Parent, panel.entries(emptyList(), ReadStatus.READY).first())
    }

    @Test
    fun extensionsUseTheLastDotAndUnknownsStayLastInEitherDirection() {
        val files = listOf(file("sub.zip", directory = true), file("b.TXT"), file("a.tar.gz"), file(".profile"),
            file("file."), file("a.txt"))
        val sort = PanelSort(SortKey.EXTENSION, foldersFirst = false)
        assertEquals(listOf("a.tar.gz", "a.txt", "b.TXT", ".profile", "file.", "sub.zip"), sort.order(files).names())
        assertEquals(listOf("a.txt", "b.TXT", "a.tar.gz", ".profile", "file.", "sub.zip"),
            sort.copy(ascending = false).order(files).names())
    }

    @Test
    fun sizeIgnoresDirectoryMetadataAndTimestampAndSizeHandleMissingValues() {
        val items = listOf(file("old", size = 200, date = 10), file("new", size = 0, date = 20),
            file("folder", directory = true, size = 99), file("missing", date = null))
        assertEquals(listOf("new", "old", "folder", "missing"),
            PanelSort(SortKey.SIZE, foldersFirst = false).order(items).names())
        assertEquals(listOf("old", "new", "folder", "missing"),
            PanelSort(SortKey.SIZE, ascending = false, foldersFirst = false).order(items).names())
        assertEquals(listOf("new", "old", "folder", "missing"),
            PanelSort(SortKey.MODIFIED, ascending = false, foldersFirst = false).order(items).names())
    }

    @Test
    fun preferenceValuesRoundTripAndInvalidFieldsUseDefaults() {
        val alternate = PanelSort(SortKey.SIZE, ascending = false, foldersFirst = false)
        assertEquals(alternate, PanelSort.decode(alternate.encode()))
        assertEquals(PanelSort(), PanelSort.decode(null))
        assertEquals(PanelSort(foldersFirst = false), PanelSort.decode("unknown,broken,false"))
    }

    @Test
    fun viewModelReordersOnePanelWithoutReadingAndKeepsCursorAndSelectionThroughRefresh() = runBlocking {
        val local = BrowserLocation.Private(listOf("local"))
        val saf = BrowserLocation.Saf("content://test/tree/doc", "doc")
        val file2 = file("File2")
        val file10 = file("File10")
        var files = listOf(file10, file2)
        val doc = FileItem(DocumentResource("doc2", "Doc2", false, null, 2, null))
        val laterDoc = FileItem(DocumentResource("doc10", "Doc10", false, null, 10, null))
        var reads = 0
        val browser = BrowserViewModel(
            readDirectory = { reads++; Result.success(if (it == local) files else listOf(laterDoc, doc)) },
            discoverVolumes = { emptyList() },
            checkAccess = { SharedAccessStatus.LEGACY_UNAVAILABLE },
            hasSafAccess = { true },
            testScope = this
        )
        val first = PanelId.FIRST
        val second = PanelId.SECOND
        browser.navigate(first, local)
        browser.navigate(second, saf)
        suspend fun ready() = withTimeout(3_000) {
            browser.state.first { it.first.status == ReadStatus.READY && it.second.status == ReadStatus.READY }
        }
        ready()
        val row = PanelEntry.File(file2)
        browser.setCursor(first, row.id)
        browser.toggleSelection(first, row)
        browser.setSort(first, PanelSort(ascending = false))
        assertEquals(2, reads)
        assertEquals(listOf("File10", "File2"), browser.state.value.first.files.names())
        assertEquals(listOf("Doc2", "Doc10"), browser.state.value.second.files.names())
        assertEquals(row.id, browser.state.value.first.cursorId)
        assertEquals(setOf(file2.resource.id), browser.state.value.first.selectedIds)

        browser.setSort(second, PanelSort(SortKey.SIZE, ascending = false))
        files = files + file("File3")
        browser.refreshAfterOperations()
        val refreshed = ready()
        assertEquals(listOf("File10", "File3", "File2"), refreshed.first.files.names())
        assertEquals(listOf("Doc10", "Doc2"), refreshed.second.files.names())
        assertEquals(row.id, refreshed.first.cursorId)
        assertEquals(setOf(file2.resource.id), refreshed.first.selectedIds)
    }

    @Test
    fun navigationUsesTheLatestSortEvenIfItChangedWhileReading() = runBlocking {
        val result = CompletableDeferred<List<FileItem>>()
        val browser = BrowserViewModel(
            readDirectory = { Result.success(result.await()) },
            discoverVolumes = { emptyList() },
            checkAccess = { SharedAccessStatus.LEGACY_UNAVAILABLE },
            hasSafAccess = { true },
            testScope = this
        )
        val panel = PanelId.FIRST
        browser.navigate(panel, BrowserLocation.Private(listOf("directory")))
        browser.setSort(panel, PanelSort(SortKey.SIZE, ascending = false))
        result.complete(listOf(file("a", size = 1), file("b", size = 5)))
        val ready = withTimeout(3_000) { browser.state.first { it.first.status == ReadStatus.READY } }
        assertEquals(listOf("b", "a"), ready.first.files.names())
    }

    @Test
    fun queuedGroupingIsCancelledWhenSortChangesDuringLoad() = runBlocking {
        val queue = ArrayDeque<Runnable>()
        val dispatcher = object : kotlinx.coroutines.CoroutineDispatcher() {
            override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) {
                queue.addLast(block)
            }
        }
        val browser = BrowserViewModel(
            readDirectory = { Result.success(List(256) { file("file-$it", size = it.toLong()) }) },
            discoverVolumes = { emptyList() },
            checkAccess = { SharedAccessStatus.PERMISSION_REQUIRED },
            hasSafAccess = { true },
            testScope = this,
            listDispatcher = dispatcher
        )
        val panel = PanelId.FIRST
        val initial = PanelSort(grouping = FileGrouping.TYPE)
        browser.setSort(panel, initial)
        browser.navigate(panel, BrowserLocation.Private())
        withTimeout(3_000) { while (queue.isEmpty()) yield() }
        val obsolete = queue.removeFirst()
        val latest = PanelSort(key = SortKey.SIZE, ascending = false)
        browser.setSort(panel, latest)
        obsolete.run()
        withTimeout(3_000) { while (queue.isEmpty()) yield() }
        queue.removeFirst().run()
        withTimeout(3_000) { while (browser.state.value.first.status != ReadStatus.READY) yield() }
        assertEquals(latest, browser.state.value.first.sort)
        assertEquals("file-255", browser.state.value.first.files.first().name)
        assertNull(browser.state.value.first.groups)
        assertEquals(PanelSort(), browser.state.value.second.sort)
    }

    private fun List<FileItem>.names() = map { it.name }

    private fun file(name: String, directory: Boolean = false, size: Long? = null, date: Long? = null) =
        FileItem(LocalResource(name, name, directory, null, size, date))
}
