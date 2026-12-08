package com.famicombro.pocketcommander.ui

import com.famicombro.pocketcommander.filesystem.OperationSource
import com.famicombro.pocketcommander.filesystem.SharedAccessStatus
import com.famicombro.pocketcommander.filesystem.SharedVolume
import com.famicombro.pocketcommander.model.DocumentResource
import com.famicombro.pocketcommander.model.FileItem
import com.famicombro.pocketcommander.model.LocalResource
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class ZipDestinationTest {
    private val source = BrowserLocation.Private(listOf("downloads"))
    private val second = BrowserLocation.Private(listOf("second"))
    private val archive = OperationSource(source, file("sample.zip"))

    @Test
    fun destinationDefaultsBesideAndCanUseTheCurrentOppositeDirectory() {
        val request = ZipDestinationRequest(archive, null, false, second)
        val rows = request.rows(emptyList())
        assertEquals(ZipDestinationRow.Shortcut(ZipDestinationChoice.BESIDE, source), rows[request.cursor])
        request.move(1, rows)
        assertEquals(ZipDestinationRow.Shortcut(ZipDestinationChoice.OPPOSITE, second), rows[request.cursor])
        request.move(1, rows)
        assertEquals(ZipDestinationRow.Shortcut(ZipDestinationChoice.PICK, null), rows[request.cursor])
        request.move(1, rows)
        assertEquals(0, request.cursor)
        val quick = ZipDestinationRequest(archive, null, false, second, preferOpposite = true)
        assertEquals(ZipDestinationChoice.OPPOSITE.ordinal, quick.cursor)
    }

    @Test
    fun directAndSafSelectorsKeepBothPanelsUntouchedOnBack() = runBlocking {
        val saf = BrowserLocation.Saf("content://test/tree/root", "root")
        val document = FileItem(DocumentResource("child", "Documents", true, null, null, null, "doc-id"))
        val selected = listOf(OperationSource(BrowserLocation.Archive(archive), file("inside.txt")))
        val model = BrowserViewModel(
            readDirectory = { Result.success(emptyList()) },
            readSearchDirectory = { location ->
                Result.success(if (location == saf) listOf(document) else listOf(file("child", true), file("data")))
            },
            discoverVolumes = { emptyList() },
            checkAccess = { SharedAccessStatus.LEGACY_UNAVAILABLE },
            hasSafAccess = { true },
            testScope = this
        )
        model.navigate(PanelId.FIRST, source)
        model.navigate(PanelId.SECOND, second)
        yield()
        val initial = model.state.value
        model.requestZipDestination(PanelId.FIRST, archive, selected)
        val request = requireNotNull(model.zipDestination)
        assertEquals(selected, request.selected)
        model.openZipPicker(request)
        assertTrue(ZipDestinationRow.OpenSaf in request.rows(emptyList()))
        model.browseZipFolder(request, second)
        yield()
        assertTrue(request.enabled(ZipDestinationRow.ChooseCurrent))
        assertEquals(listOf(second.copy(segments = listOf("second", "child"))), request.picker?.folders)
        model.browseZipFolder(request, saf)
        yield()
        assertEquals(saf.child(document), request.picker?.folders?.single())
        assertArrayEquals(initial.second.files.toTypedArray(), model.state.value.second.files.toTypedArray())
        model.backFromZipDestination(request)
        assertNull(request.picker?.location)
        model.backFromZipDestination(request)
        assertNull(request.picker)
        model.backFromZipDestination(request)
        assertNull(model.zipDestination)
        assertEquals(initial, model.state.value)
    }

    @Test
    fun unavailableOppositeIsSkippedAndReadOnlyVolumeCannotBeConfirmed() {
        val volume = SharedVolume(File("read-only"), "Card", true, false)
        val location = BrowserLocation.Shared(volume)
        val request = ZipDestinationRequest(archive, emptyList(), true, location, preferOpposite = true)
        val rows = request.rows(listOf(volume))
        assertFalse(request.enabled(rows[1]))
        request.move(1, rows)
        assertEquals(2, request.cursor)
        request.picker = ZipFolderPicker().apply { this.location = location }
        assertFalse(request.enabled(ZipDestinationRow.ChooseCurrent))
    }

    private fun file(name: String, directory: Boolean = false) =
        FileItem(LocalResource(name, name, directory, null, null, null))
}
