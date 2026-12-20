package com.famicombro.pocketcommander.ui

import com.famicombro.pocketcommander.filesystem.*
import com.famicombro.pocketcommander.model.FileItem
import com.famicombro.pocketcommander.model.LocalResource
import com.famicombro.pocketcommander.ui.theme.ThemeFile
import java.io.IOException
import java.nio.file.Files
import java.nio.file.attribute.FileTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ThemeDocumentsTest {
    @get:Rule val temporary = TemporaryFolder()
    private val theme = ThemeFile.read("""{"version":1,"name":"A","colors":{"extension":"#AA88FF"}}""".byteInputStream())

    @Test fun suffixAndNameValidation() {
        assertEquals("Mint.pctheme", themeExportName(" Mint "))
        assertEquals("A.PCTHEME", themeExportName("A.PCTHEME"))
        for (invalid in listOf("", " ", ".pctheme", "../escape", "..", "a\\b", "x\u0000y")) {
            assertThrows(IOException::class.java) { themeExportName(invalid) }
        }
    }

    @Test fun importPickerFiltersAndNavigatesWithoutChangingOriginalPanels() = runBlocking {
        val folder = BrowserLocation.Private()
        fun entry(name: String, directory: Boolean = false) =
            FileItem(LocalResource(name, name, directory, null, null, null))
        val data = listOf(entry("dir", true), entry("one.PCTHEME"), entry("two.pctheme.json"), entry("other.txt"))
        val browser = BrowserViewModel(
            readDirectory = { Result.success(data) }, discoverVolumes = { emptyList() },
            checkAccess = { SharedAccessStatus.LEGACY_UNAVAILABLE }, hasSafAccess = { false }, testScope = this
        )
        browser.navigate(PanelId.FIRST, folder)
        yield()
        val before = browser.state.value
        val picker = browser.createFolderBrowser(this, includeThemes = true)
        browser.initializeFolderBrowser(picker)
        yield()
        val visible = picker.state.value.first.files
        assertEquals(listOf("dir", "one.PCTHEME"), visible.map { it.name })
        picker.openEntry(PanelId.FIRST, PanelEntry.File(visible.first()))
        yield()
        assertEquals(BrowserLocation.Private(listOf("dir")), picker.state.value.first.location)
        val export = browser.createFolderBrowser(this)
        browser.initializeFolderBrowser(export)
        yield()
        assertEquals(listOf("dir"), export.state.value.first.files.map { it.name })
        assertSame(before, browser.state.value)
    }

    @Test fun verifiedExportCancelReplaceAndImport() = runBlocking {
        val root = temporary.newFolder().toPath().toRealPath()
        val folder = LocalOperationNode(root, root)
        val cache = OperationCache(temporary.newFolder())
        val target = root.resolve("A.pctheme")
        assertTrue(exportThemeDocument(theme, "A", folder, cache) { error("Unexpected conflict") })
        val original = Files.readAllBytes(target)
        val imported = readThemeDocument(LocalOperationNode(root, target))
        assertEquals(ThemeFile.encode(theme), ThemeFile.encode(imported))
        val next = theme.copy(name = "B")
        Files.setLastModifiedTime(target, FileTime.fromMillis(1_700_000_000_000L))
        var prompted = false
        try {
            exportThemeDocument(next, "A", folder, cache) {
                prompted = true
                ConflictChoice.CANCEL
            }
            fail("Missing cancellation")
        } catch (_: CancellationException) {
            assertTrue(prompted)
        }
        assertArrayEquals(original, Files.readAllBytes(target))
        assertTrue(exportThemeDocument(next, "A.pctheme", folder, cache) {
            assertTrue(it.canReplace)
            ConflictChoice.REPLACE
        })
        assertEquals("B", readThemeDocument(LocalOperationNode(root, target)).name)
        assertEquals(1, root.toFile().listFiles()!!.size)
    }

    @Test fun inaccessibleSourceAndDestinationLeaveExistingDataIntact() {
        val root = temporary.newFolder().toPath().toRealPath()
        val existing = Files.write(root.resolve("A.pctheme"), "original".toByteArray())
        var revoked = false
        val denied = LocalOperationNode(root, root, access = { if (revoked) throw SecurityException() })
        val input = LocalOperationNode(root, existing, access = { if (revoked) throw SecurityException() })
        revoked = true
        assertThrows(SecurityException::class.java) {
            runBlocking { exportThemeDocument(theme, "A", denied, OperationCache(temporary.newFolder())) { error("Conflict") } }
        }
        assertThrows(SecurityException::class.java) {
            runBlocking { readThemeDocument(input) }
        }
        assertEquals("original", existing.toFile().readText())
    }
}
