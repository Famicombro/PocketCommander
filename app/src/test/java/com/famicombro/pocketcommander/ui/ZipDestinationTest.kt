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
        val choices = ZipDestinationChoice.entries
        assertEquals(source, request.location(choices[request.cursor]))
        request.move(1)
        assertEquals(second, request.location(choices[request.cursor]))
        request.move(1)
        assertEquals(ZipDestinationChoice.PICK, choices[request.cursor])
        request.move(1)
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
            readDirectory = { Result.success(listOf(if (it == source) archive.item else file("other.txt"))) },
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
        model.setDisplay(DisplayMode.DUAL)
        yield()
        val entry = PanelEntry.File(archive.item)
        model.setCursor(PanelId.FIRST, entry.id)
        model.toggleSelection(PanelId.FIRST, entry)
        model.rememberPosition(PanelId.FIRST, source, model.state.value.first.request, ListPosition(entry.id, 12))
        val initial = model.state.value
        model.requestZipDestination(PanelId.FIRST, archive, selected)
        val request = requireNotNull(model.zipDestination)
        assertEquals(selected, request.selected)
        model.openZipPicker(request)
        assertTrue(request.browsing)
        val picker = model.createFolderBrowser(this)
        model.initializeFolderBrowser(picker, request.archive.parent)
        yield()
        assertEquals(DisplayMode.DUAL, picker.state.value.mode)
        assertEquals(second, picker.state.value.second.location)
        assertEquals(listOf("child"), picker.state.value.second.files.map { it.name })
        picker.activate(PanelId.SECOND)
        picker.navigate(PanelId.SECOND, saf)
        yield()
        picker.openDirectory(PanelId.SECOND, picker.state.value.second.files.single())
        assertEquals(saf.child(document), picker.state.value.second.location)
        assertEquals(initial, model.state.value)
        model.backFromZipDestination(request)
        assertNull(model.zipDestination)
        assertEquals(initial, model.state.value)
    }

    @Test
    fun unavailableOppositeIsSkippedAndReadOnlyVolumeCannotBeConfirmed() {
        val volume = SharedVolume(File("read-only"), "Card", true, false)
        val location = BrowserLocation.Shared(volume)
        val request = ZipDestinationRequest(archive, emptyList(), true, location, preferOpposite = true)
        assertFalse(request.enabled(ZipDestinationChoice.OPPOSITE))
        request.move(1)
        assertEquals(2, request.cursor)
        assertNull(location.zipWritableLocation())
    }

    private fun file(name: String, directory: Boolean = false) =
        FileItem(LocalResource(name, name, directory, null, null, null))
}
