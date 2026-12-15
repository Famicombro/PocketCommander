package com.famicombro.pocketcommander.ui

import com.famicombro.pocketcommander.filesystem.ZipArchive
import com.famicombro.pocketcommander.filesystem.OperationSource
import com.famicombro.pocketcommander.input.InputAction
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
    fun indexedSummaryReadsOnlySelectedIdsAndKeepsUnknownSizes() = runBlocking {
        val items = listOf(file("known", 42), file("unknown", null), file("other", 99))
        val requested = mutableListOf<String>()
        val result = summarizeSelection(emptyList(), linkedSetOf("known", "unknown", "missing")) { id ->
            requested += id
            items.firstOrNull { it.resource.id == id }
        }
        assertEquals(SelectionSummary(2, 0, 42, 1), result)
        assertEquals(listOf("known", "unknown", "missing"), requested)
    }

    @Test fun exactNamesSurviveMenuAndRenameButtonNavigation() {
        val directory = BrowserLocation.Private()
        val long = "пример_".repeat(16) + ".PcE"
        for (name in listOf(long, "example.pce at main · sample", ".hidden", "no extension")) {
            val saf = FileItem(DocumentResource("content://example/42", name, false, null, 1, null, "42"))
            for (item in listOf(file(name, 1), saf)) {
                val panel = PanelState(files = listOf(item), status = ReadStatus.READY)
                val subject = ContextSubject.from(panel, listOf(OperationSource(directory, item))) as ContextSubject.Item
                assertEquals(name, subject.name)
                if (name == long) assertEquals("PcE", subject.extension)
                val operations = BrowserOperations()
                operations.editName(PanelId.FIRST, directory, OperationSource(directory, item))
                val dialog = operations.dialog as FileOperationDialog.Name
                val original = dialog.value
                assertEquals(name, original.text)
                if (name == long) assertEquals(name.length - 4, original.selection.end)
                var accepted = false
                val nav = dialog.navigation
                fun press(action: InputAction) = nav.handle(action, { dialog.value },
                    { dialog.value = it }, { accepted = true }, operations::close)
                press(InputAction.MOVE_UP)
                press(InputAction.OPEN)
                assertFalse(accepted)
                assertTrue(nav.editing)
                press(InputAction.MOVE_DOWN)
                repeat(20) {
                    press(InputAction.PAGE_UP)
                    press(InputAction.PAGE_UP)
                    assertFalse(nav.confirm)
                    press(InputAction.MOVE_UP)
                    assertTrue(nav.editing)
                    press(InputAction.MOVE_DOWN)
                    press(InputAction.MOVE_DOWN)
                    assertFalse(nav.editing)
                    assertFalse(nav.confirm)
                    press(InputAction.PAGE_DOWN)
                    press(InputAction.PAGE_DOWN)
                    assertTrue(nav.confirm)
                }
                assertSame(original, dialog.value)
                press(InputAction.MOVE_UP)
                press(InputAction.PAGE_UP)
                assertEquals(0, dialog.value.selection.start)
                press(InputAction.PAGE_DOWN)
                assertEquals(1, dialog.value.selection.start)
                assertEquals(name, dialog.value.text)
                press(InputAction.MOVE_DOWN)
                press(InputAction.OPEN)
                assertTrue(accepted)
                press(InputAction.BACK)
                assertNull(operations.dialog)
            }
        }
    }

    @Test
    fun datesUseModificationMetadataOnlyWhenEnabledAndPresent() {
        val timestamp = Instant.parse("2026-12-10T12:00:00Z").toEpochMilli()
        val local = FileItem(LocalResource("one", "one", false, null, 256, timestamp))
        val saf = FileItem(DocumentResource("two", "two", true, null, null, timestamp))
        assertEquals("256 B · 12.00 10.12.26", fileRowDetails(local, true, ZoneOffset.UTC))
        assertEquals("256 B", fileRowDetails(local, false, ZoneOffset.UTC))
        assertEquals("15.00 10.12.26", fileRowDetails(saf, true, ZoneOffset.ofHours(3)))
        assertEquals("—", fileRowDetails(saf, false, ZoneOffset.UTC))
        assertEquals("256 B · —", fileRowDetails(file("a", 256), true, ZoneOffset.UTC))
        assertEquals("— · —", fileRowDetails(file("b", null), true, ZoneOffset.UTC))
        val early = Instant.parse("2026-01-03T22:04:00Z").toEpochMilli()
        val entry = FileItem(LocalResource("three", "three", false, null, null, early))
        assertEquals("— · 01.04 04.01.26", fileRowDetails(entry, true, ZoneOffset.ofHours(3)))
    }

    @Test
    fun rowExtensionPreservesCaseAndRespectsDotfilesAndFolders() {
        assertEquals("SAV", file("game.slot.SAV", 1).fileExtension())
        assertEquals("cfg", file(".game.cfg", 1).fileExtension())
        for (name in listOf(".hidden", "plain", "trailing.")) assertNull(file(name, 0).fileExtension())
        assertNull(file("game.dir", null, true).fileExtension())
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
            assertEquals("12.00 10.12.26", fileRowDetails(explicit, true, ZoneOffset.UTC))
            assertEquals("—", fileRowDetails(implicit, true, ZoneOffset.UTC))
            assertEquals("0 B · 12.00 10.12.26", fileRowDetails(file, true, ZoneOffset.UTC))
        }
    }
}
