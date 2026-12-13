package com.famicombro.pocketcommander.ui

import androidx.compose.ui.text.input.TextFieldValue
import com.famicombro.pocketcommander.filesystem.SharedAccessStatus
import com.famicombro.pocketcommander.model.FileItem
import com.famicombro.pocketcommander.model.LocalResource
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class FileGroupingTest {
    private fun file(name: String, size: Long? = null, date: Long? = null, folder: Boolean = false) =
        FileItem(LocalResource(name, name, folder, null, size, date))

    @Test fun typesAndSortAreIndependent() {
        val files = listOf(file("a.Xyz", date = 1), file(".profile"), file("b.xyz", date = 2),
            file("d.zip", folder = true), file("a.apk"))
        val sort = PanelSort(SortKey.MODIFIED, ascending = false, grouping = FileGrouping.TYPE)
        val order = sort.arrange(files) { it }
        assertEquals(listOf("d.zip", "a.apk", "b.xyz", "a.Xyz", ".profile"), order.items.map { it.name })
        val groups = order.groups!!
        assertEquals("XYZ", groups.header(files[2].resource.id, null)?.extension)
        assertNull(groups.header(files[0].resource.id, files[2].resource.id))
        assertEquals(Bucket.NO_EXTENSION, groups.header(files[1].resource.id, null)?.bucket)
        assertEquals("a.Xyz", sort.copy(ascending = true).order(files)[2].name)
        val panels = listOf(sort, PanelSort(grouping = FileGrouping.SIZE))
        assertEquals(panels, panels.map { PanelSort.decode(it.encode()) })
        assertEquals(PanelSort(SortKey.SIZE, false), PanelSort.decode("SIZE,false,true"))
    }

    @Test fun sizeBoundaries() {
        val classifier = GroupClassifier(FileGrouping.SIZE)
        val mb = 1024L * 1024
        val sizes = listOf(null, -1L, 0L, 1L, 1023L, 1024L, mb-1, mb, 100*mb-1, 100*mb, 1024*mb-1, 1024*mb)
        assertEquals(listOf(Bucket.UNKNOWN_SIZE, Bucket.UNKNOWN_SIZE, Bucket.EMPTY, Bucket.SMALL, Bucket.SMALL,
            Bucket.KB, Bucket.KB, Bucket.MB, Bucket.MB, Bucket.LARGE, Bucket.LARGE, Bucket.GB),
            sizes.map { classifier.group(file("x", it)).bucket })
        assertEquals(Bucket.FOLDERS, classifier.group(file("dir", 0, folder = true)).bucket)
    }

    @Test fun calendarUsesLocalMidnightAndMonday() {
        val zone = ZoneId.of("Asia/Tokyo")
        val today = LocalDate.of(2026, 3, 26)
        val classifier = GroupClassifier(FileGrouping.DATE, zone, today)
        assertEquals(listOf(Bucket.TODAY, Bucket.YESTERDAY, Bucket.THIS_WEEK, Bucket.LAST_WEEK,
            Bucket.LAST_WEEK, Bucket.THIS_MONTH, Bucket.EARLIER, Bucket.UNKNOWN_DATE),
            listOf(0L, 1L, 3L, 4L, 10L, 11L, 26L, -1L).map {
                classifier.group(file("x", date = today.minusDays(it).atStartOfDay(zone).toInstant().toEpochMilli())).bucket
            })
        assertEquals(Bucket.UNKNOWN_DATE, classifier.group(file("x")).bucket)
    }

    @Test fun navigationSelectionAndRefreshUseOnlyFileRows() = runBlocking {
        var files = listOf(file("a.zip", 1), file("z.apk", 2))
        val browser = BrowserViewModel(readDirectory = { Result.success(files) }, discoverVolumes = { emptyList() },
            checkAccess = { SharedAccessStatus.LEGACY_UNAVAILABLE }, hasSafAccess = { true }, testScope = this)
        val id = PanelId.FIRST
        browser.navigate(id, BrowserLocation.Private(listOf("dir")))
        suspend fun ready() = withTimeout(3000) { browser.state.first { it.first.status == ReadStatus.READY }.first }
        ready()
        browser.setSort(id, PanelSort(grouping = FileGrouping.TYPE))
        val rows = browser.state.value.first.entries(emptyList(), ReadStatus.READY)
        assertEquals(3, rows.size)
        assertEquals(PanelEntry.Parent, rows.first())
        browser.setCursor(id, rows[1].id)
        browser.beginSelectionHold(id, rows[1])
        browser.moveCursor(rows, 1)
        browser.endSelectionHold()
        browser.setSort(id, PanelSort(grouping = FileGrouping.SIZE))
        assertEquals(rows[2].id, browser.state.value.first.cursorId)
        assertEquals(files.map { it.resource.id }.toSet(), browser.state.value.first.selectedIds)
        assertEquals(FileGrouping.NONE, browser.state.value.second.sort.grouping)
        files = files + file("b", 0)
        browser.refreshAfterOperations()
        assertEquals(Bucket.EMPTY, ready().groups?.header(files.last().resource.id, null)?.bucket)
    }

    @Test fun searchInheritsPanelOrder() = runBlocking {
        val search = BrowserSearch({ Result.success(listOf(file("x.zip"), file("x.apk"))) }) {
            PanelSort(grouping = FileGrouping.TYPE)
        }
        search.open(PanelId.SECOND, BrowserLocation.Private(listOf("dir")))
        val draft = search.session as SearchSession.Draft
        draft.value = TextFieldValue("x")
        search.submit(draft, this)
        val results = search.session as SearchSession.Results
        withTimeout(3000) { while (results.searching) yield() }
        assertEquals("APK", results.groups?.header(results.matches.first().id, null)?.extension)
    }

    @Test fun largeListsKeepAllIdsAndOneHeadingPerGroup() {
        for (size in listOf(10_000, 50_000)) {
            val files = List(size) { file("f${size-it}.e${it%37}", it.toLong(), 1L) }
            for (mode in listOf(FileGrouping.TYPE, FileGrouping.SIZE, FileGrouping.DATE)) {
                val order = PanelSort(grouping = mode).arrange(files) { it }
                val ids = order.items.map { it.resource.id }
                assertEquals(files.map { it.resource.id }.toSet(), ids.toSet())
                assertEquals(size, ids.size)
                val headings = ids.mapIndexedNotNull { i, id -> order.groups!!.header(id, ids.getOrNull(i-1)) }
                assertEquals(when (mode) { FileGrouping.TYPE -> 37; FileGrouping.SIZE -> 3; else -> 1 }, headings.size)
                assertEquals(headings.distinct(), headings)
            }
        }
    }
}
