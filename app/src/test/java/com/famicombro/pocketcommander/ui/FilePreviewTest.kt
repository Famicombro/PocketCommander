package com.famicombro.pocketcommander.ui

import com.famicombro.pocketcommander.model.*
import org.junit.Assert.*
import org.junit.Test

class FilePreviewTest {
    @Test fun independentSwitchesAndLegacySettings() {
        assertEquals(PanelView(true, GridSize.LARGE), PanelView.decode("true,LARGE"))
        for (mask in 0..7) {
            val view = PanelView(previews = mask)
            assertEquals(view, PanelView.decode(view.encode()))
            listOf("PHOTO.JPG", "clip.mp4", "app.apk").forEachIndexed { index, name ->
                val type = Preview.entries[index]
                val item = FileItem(LocalResource(name, name, false, null, null, null))
                assertEquals(type.takeIf { mask and it.bit != 0 }, previewType(item, mask))
            }
        }
    }

    @Test fun unsupportedProvidersAndDirectories() {
        fun document(name: String, mime: String?) =
            FileItem(DocumentResource("content://test/1", name, false, mime, null, null))
        assertNull(previewType(document("app.apk", null), 7))
        assertNull(previewType(document("book.zip", null), 7))
        assertEquals(Preview.VIDEO, previewType(document("clip", "video/mp4"), 2))
        assertEquals(Preview.IMAGE, previewType(document("photo", "image/png"), 1))
        assertNull(previewType(FileItem(LocalResource("dir", "dir.jpg", true, null, null, null)), 7))
    }

    @Test fun boundedDecode() {
        assertEquals(16 to 12, previewSize(16, 12))
        assertEquals(192 to 96, previewSize(8000, 4000))
        assertEquals(1 to 192, previewSize(1, 100000))
        assertTrue(runCatching { previewSize(-1, 0) }.isFailure)
    }
}
