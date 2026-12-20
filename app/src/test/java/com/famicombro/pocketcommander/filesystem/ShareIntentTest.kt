package com.famicombro.pocketcommander.filesystem

import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Test

class ShareIntentTest {
    private val direct = ShareStream("content://example.open/token", "image/png")
    private val saf = ShareStream("content://example/tree/a%3Ab/document/a%3Ab%2Fc", "image/jpeg")

    @Test fun singleFileUsesReadOnlySend() {
        val spec = ShareIntentSpec(listOf(direct))
        assertEquals(Intent.ACTION_SEND, spec.action)
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, spec.flags)
        assertEquals("image/png", spec.type)
        assertEquals(direct.uri, spec.streams.single().uri)
    }

    @Test fun multipleStreamsKeepOrderAndOnlyReadPermission() {
        val spec = ShareIntentSpec(listOf(saf, direct))
        assertEquals(Intent.ACTION_SEND_MULTIPLE, spec.action)
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, spec.flags)
        assertEquals(listOf(saf.uri, direct.uri), spec.streams.map { it.uri })
        assertEquals("image/*", spec.type)
        assertEquals("*/*", ShareIntentSpec(listOf(saf, direct.copy(mime = "text/plain"))).type)
        assertEquals("image/png", ShareIntentSpec(listOf(saf.copy(mime = direct.mime), direct)).type)
    }

    @Test fun rejectEmptyOrUnsafeSelectionBeforeLaunch() {
        for (uri in listOf("file:///example", "content:///example", "https://example.test/x", "")) {
            org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
                ShareIntentSpec(listOf(saf, direct.copy(uri = uri)))
            }
        }
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { ShareIntentSpec(emptyList()) }
    }
}
