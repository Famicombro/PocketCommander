package com.famicombro.pocketcommander.filesystem

import com.famicombro.pocketcommander.R.string as Msg
import com.famicombro.pocketcommander.appText
import java.io.File
import java.io.IOException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OperationCacheTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun expiresOnlyOwnedInactiveFilesIncludingLegacyStaging() {
        val root = temporary.root
        val cache = OperationCache(root, maxAgeMillis = 100, now = { 10_000 }, availableBytes = { null })
        cache.create().use { active ->
            val payload = File(active.directory, "active.zip").apply { writeText("keep") }
            active.directory.setLastModified(9_000)
            val expired = orphan(root, 1, 1, 9_000)
            val fresh = orphan(root, 2, 1, 9_950)
            val legacy = File(root, "archive-101.zip").apply { writeText("old"); setLastModified(9_000) }
            val foreign = File(root, "archive-not-ours.zip").apply { writeText("keep"); setLastModified(9_000) }

            cache.trim()

            assertFalse(expired.exists())
            assertFalse(legacy.exists())
            assertTrue(fresh.exists())
            assertTrue(foreign.exists())
            assertEquals("keep", payload.readText())
        }
    }

    @Test
    fun reclaimsOldestIdleBytesFirstAndCountsAnActiveAnonymousSnapshot() {
        val root = temporary.root
        val cache = OperationCache(root, byteLimit = 12, now = { 10_000 }, availableBytes = { 100 })
        cache.create(expectedBytes = 8, anonymous = true).use { snapshot ->
            val oldest = orphan(root, 1, 5, 9_000)
            val newer = orphan(root, 2, 4, 9_500)
            cache.trim()
            assertFalse(oldest.exists())
            assertTrue(newer.exists())
            assertTrue(snapshot.directory.isDirectory)
        }
    }

    @Test
    fun softLimitDoesNotBlockALargeFileButPhysicalShortageDoes() {
        val root = temporary.root
        var available = 100L
        val cache = OperationCache(root, byteLimit = 8, availableBytes = { available })
        cache.create(expectedBytes = 50).use { stage ->
            val keep = File(stage.directory, "large.zip").apply { writeBytes(ByteArray(50)) }
            available = 2
            val error = runCatching { cache.create(expectedBytes = 3) }.exceptionOrNull()
            assertTrue(error is IOException)
            assertEquals(appText(Msg.pc_not_enough_space), error?.message)
            assertEquals(50L, keep.length())
        }
        assertEquals(0, File(root, "file-operations").list()?.size)
    }

    @Test
    fun diskPressureReclaimsAnOwnedOrphanBeforeRejectingTheOperation() {
        val root = temporary.root
        val legacy = File(root, "archive-101.zip").apply { writeBytes(ByteArray(8)) }
        val cache = OperationCache(root, byteLimit = 100, availableBytes = { if (legacy.exists()) 2L else 10L })
        cache.create(expectedBytes = 5).use { stage ->
            assertFalse(legacy.exists())
            assertTrue(stage.directory.isDirectory)
        }
    }

    private fun orphan(root: File, number: Int, bytes: Int, modified: Long): File =
        File(root, "file-operations/op-$number").apply {
            check(mkdir())
            File(this, "archive.zip").writeBytes(ByteArray(bytes))
            check(setLastModified(modified))
        }
}
