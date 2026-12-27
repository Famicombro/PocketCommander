package com.famicombro.pocketcommander.ui

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class AppUpdatesTest {
    private val repo = "https://api.github.com/repos/Famicombro/PocketCommander"
    private val json = """{"tag_name":"v0.9.9","name":"Release","body":"versionCode: 233\r\nFixes","draft":false,"prerelease":false,"html_url":"$RELEASES_PAGE/tag/v0.9.9"}"""
    private fun read(body: String, installed: Int = 232) = checkRelease(installed, { false }) {
        assertEquals("$repo/releases/latest", it)
        200 to body
    }

    @Test fun comparesAndroidCodesOnly() {
        val result = read(json)
        assertEquals(UpdateStatus.NEW, result.status)
        assertEquals("Fixes", result.notes)
        assertEquals("v0.9.9", result.tag)
        assertEquals(UpdateStatus.CURRENT, read(json, 233).status)
        assertEquals(UpdateStatus.CURRENT, read(json.replace("v0.9.9", "v10.0.0"), 234).status)
    }

    @Test fun rejectsBadData() {
        for (invalid in listOf("{}", "{", json.replace("233", "2147483648"), json.replace("233", "-1"),
            json.replace("233", "2.3"), json.replace("233", "233\\nversionCode: 241"),
            json.replace("versionCode", "id"), json.replace("false", "true"))) {
            assertEquals(UpdateStatus.INVALID, read(invalid).status)
        }
    }

    @Test fun fixedDestination() {
        assertEquals("https://github.com/Famicombro/PocketCommander/releases", RELEASES_PAGE)
        assertEquals(UpdateStatus.INVALID, read(json.replace(RELEASES_PAGE, "https://example.org")).status)
        assertEquals(UpdateStatus.UNAVAILABLE, checkRelease(232, { false }) { 302 to "" }.status)
    }

    @Test fun connectionErrors() {
        assertEquals(UpdateStatus.OFFLINE, checkRelease(232, { true }) { throw IOException() }.status)
        assertEquals(UpdateStatus.UNAVAILABLE, checkRelease(232, { false }) { throw IOException() }.status)
        for (code in listOf(403, 429, 503))
            assertEquals(UpdateStatus.UNAVAILABLE, checkRelease(232, { false }) { code to "" }.status)
    }

    @Test fun distinguishesMissingReleaseFromPrivateRepository() {
        fun probe(status: Int) = checkRelease(232, { false }) {
            if (it == "$repo/releases/latest") 404 to "" else {
                assertEquals(repo, it)
                status to """{"full_name":"Famicombro/PocketCommander"}"""
            }
        }.status
        assertEquals(UpdateStatus.EMPTY, probe(200))
        assertEquals(UpdateStatus.INACCESSIBLE, probe(404))
        assertEquals(UpdateStatus.UNAVAILABLE, probe(503))
    }
}
