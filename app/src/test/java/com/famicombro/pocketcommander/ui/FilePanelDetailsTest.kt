package com.famicombro.pocketcommander.ui

import com.famicombro.pocketcommander.filesystem.ZipArchive
import com.famicombro.pocketcommander.model.DocumentResource
import com.famicombro.pocketcommander.model.FileItem
import com.famicombro.pocketcommander.model.LocalResource
import java.time.Instant
import java.time.ZoneOffset
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FilePanelDetailsTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun file(id: String, size: Long?, directory: Boolean = false) =
        FileItem(LocalResource(id, id, directory, null, size, null))

    @Test
    fun summaryCountsSingleGroupedAndClearedSelections() = runBlocking {
        val entries = listOf(file("a", 5_000_000_000), file("b", 12), file("c", 30))
        assertEquals(SelectionSummary(1, 0, 5_000_000_000, 0), summarizeSelection(entries, setOf("a")))
        assertEquals(SelectionSummary(2, 0, 5_000_000_012, 0), summarizeSelection(entries, setOf("a", "b")))
        assertNull(summarizeSelection(entries, emptySet()))
        assertNull(summarizeSelection(entries, setOf("missing")))
    }

    @Test
    fun summaryIgnoresFolderSizeDescendantsAndDuplicateRows() = runBlocking {
        val folder = file("dir", 500, directory = true)
        val sibling = file("file", 100)
        val entries = listOf(folder, sibling, sibling, file("unknown", null))
        assertEquals(SelectionSummary(2, 1, 100, 1),
            summarizeSelection(entries, setOf("dir", "dir/child", "file", "unknown")))
        assertEquals(SelectionSummary(0, 1, 0, 0), summarizeSelection(entries, setOf("dir")))
    }

    @Test
    fun summaryKeepsUnknownSizeAndCannotWrapByteTotal() = runBlocking {
        val entries = listOf(file("huge", Long.MAX_VALUE), file("small", 1), file("unknown", null))
        assertEquals(SelectionSummary(2, 0, null, 0), summarizeSelection(entries, setOf("huge", "small")))
        assertEquals(SelectionSummary(1, 0, 0, 1), summarizeSelection(entries, setOf("unknown")))
    }

    @Test
    fun datesUseModificationMetadataOnlyWhenEnabledAndPresent() {
        val timestamp = Instant.parse("2026-12-10T12:00:00Z").toEpochMilli()
        val local = FileItem(LocalResource("one", "one", false, null, 256, timestamp))
        val saf = FileItem(DocumentResource("two", "two", true, null, null, timestamp))
        assertEquals("256 B · 10.12.2026", fileRowDetails(local.size, local.lastModified, true, ZoneOffset.UTC))
        assertEquals("256 B", fileRowDetails(local.size, local.lastModified, false, ZoneOffset.UTC))
        assertEquals("10.12.2026", fileRowDetails(saf.size, saf.lastModified, true, ZoneOffset.UTC))
        assertNull(fileRowDetails(saf.size, saf.lastModified, false, ZoneOffset.UTC))
        assertEquals("256 B", fileRowDetails(256, null, true, ZoneOffset.UTC))
        assertNull(fileRowDetails(null, 0, true, ZoneOffset.UTC))
    }

    @Test
    fun zipShowsDatesForRealEntriesAndLeavesImplicitDirectoryUndated() = runBlocking {
        val archive = temporary.newFile("example.zip")
        val timestamp = Instant.parse("2026-12-10T12:00:00Z").toEpochMilli()
        ZipOutputStream(archive.outputStream()).use { output ->
            for (name in listOf("explicit/", "implicit/file.txt")) {
                output.putNextEntry(ZipEntry(name).apply { time = timestamp })
                output.closeEntry()
            }
        }
        ZipArchive.read(archive) { root, _ ->
            val explicit = root.children.getValue("explicit").item()
            val implicit = root.children.getValue("implicit").item()
            val file = root.children.getValue("implicit").children.getValue("file.txt").item()
            assertEquals("10.12.2026", fileRowDetails(explicit.size, explicit.lastModified, true, ZoneOffset.UTC))
            assertNull(fileRowDetails(implicit.size, implicit.lastModified, true, ZoneOffset.UTC))
            assertEquals("0 B · 10.12.2026", fileRowDetails(file.size, file.lastModified, true, ZoneOffset.UTC))
        }
    }
}
