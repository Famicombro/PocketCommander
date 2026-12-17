package com.famicombro.pocketcommander.filesystem

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FileMimeTypeTest {
    private val types = mapOf(
        "doc" to "application/msword",
        "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "pdf" to "application/pdf",
        "jpg" to "image/jpeg",
        "png" to "image/png",
        "mp3" to "audio/mpeg",
        "mp4" to "video/mp4",
        "zip" to "application/zip",
        "apk" to APK_MIME_TYPE
    )

    @Test
    fun extensionLookupHandlesDocumentsMediaArchivesAndApk() {
        for ((extension, type) in types) {
            assertEquals(type, externalFileMimeType("sample.${extension.uppercase()}", null, types::get))
        }
        assertEquals("application/zip", externalFileMimeType("sample.backup.zip", null, types::get))
    }

    @Test
    fun concreteProviderTypeWinsAndGenericTypesUseTheName() {
        assertEquals("image/png", externalFileMimeType("photo.jpg", "image/png") { error("Unnecessary lookup") })
        for (providerType in listOf(null, " ", "Application/Octet-Stream")) {
            assertEquals(types.getValue("docx"), externalFileMimeType("report.DOCX", providerType, types::get))
        }
        assertEquals("application/pdf", externalFileMimeType("report", "application/pdf", types::get))
    }

    @Test
    fun unknownTypesAndNamesWithoutAnExtensionFallBack() {
        assertEquals("application/octet-stream", externalFileMimeType("sample.unknown", null, types::get))
        for (name in listOf("pdf", ".pdf", "sample.")) {
            assertNull(fileMimeType(name) { error("No extension") })
            assertEquals("application/octet-stream", externalFileMimeType(name, null) { error("No extension") })
        }
    }
}
