package com.famicombro.pocketcommander.ui

import com.famicombro.pocketcommander.model.FileItem
import com.famicombro.pocketcommander.model.LocalResource
import org.junit.Assert.assertEquals
import org.junit.Test

class GridDocumentIconTest {
    @Test fun categoriesUseLastExtensionAndMimeFallback() {
        fun check(name: String, expected: GridMark, mime: String? = null) {
            val resource = LocalResource(name, name, false, mime, null, null)
            assertEquals(expected, documentMark(FileItem(resource)))
        }
        check("file", GridMark.PLAIN)
        check("disc.bin", GridMark.PLAIN)
        check("game.gba.7Z", GridMark.ARCHIVE)
        check("photo.JPG", GridMark.IMAGE)
        check("clip", GridMark.VIDEO, "video/mp4")
        check("album.flac", GridMark.AUDIO)
        check("app.apk", GridMark.APK)
        check("readme.md", GridMark.TEXT)
        check("game.NES", GridMark.ROM)
    }
}
