package com.famicombro.pocketcommander.filesystem

import com.famicombro.pocketcommander.R.string as Msg
import com.famicombro.pocketcommander.appText
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

@RunWith(Parameterized::class)
class ArchiveIntegrityTest(private val extension: String) {
    companion object {
        @JvmStatic @Parameterized.Parameters(name = "{0}")
        fun formats() = listOf("zip", "7z")
    }

    @get:Rule val folder = TemporaryFolder()

    @Test fun saveNewThenReplaceWithoutCopyBarrier() {
        val root = folder.root.toPath().toRealPath()
        val cache = OperationCache(folder.newFolder("staging"))
        val dest = LocalOperationNode(root, Files.createDirectory(root.resolve("dest")))
        val item = root.resolve("input")
        val name = "result.$extension"
        val observer = object : OperationObserver {
            override fun fileStarted(name: String) {}
            override fun bytesProcessed(count: Long) {}
            override fun fileProcessed() {}
        }
        runBlocking {
            repeat(2) { index ->
                val data = byteArrayOf(index.toByte(), 42)
                val src = LocalOperationNode(root, Files.write(item, data))
                val stats = ReplacementTimings()
                cache.withNewArchive(Compression.NORMAL, name, listOf(src), observer, {}) { staged ->
                    FileOperations(timings = stats).copy(staged, dest, onConflict = { ConflictChoice.REPLACE })
                }
                assertEquals(index, stats.published)
                assertTrue(stats.fileSync.report().contains("fileSyncCount=0 "))
                requireNotNull(archiveFormat(name)).read(dest.path.resolve(name).toFile()) { tree, node ->
                    val entry = node(tree.at(listOf("input")), "input")
                    assertArrayEquals(data, entry.openRead().use { it.readBytes() })
                }
            }
        }
    }

    @Test fun shortRead() = checkArchive(100, 60)
    @Test fun overrun() = checkArchive(60, 100)
    @Test fun shortSecondEntry() = checkArchive(100, 60, multiple = true)
    @Test fun failedReplacement() = checkArchive(100, 60, replace = true)
    @Test fun unknownSize() = checkArchive(null, 60)
    @Test fun emptyFile() = checkArchive(0, 0)
    @Test fun exactSizeAcrossBuffers() = checkArchive(70000, 70000)

    private fun checkArchive(expected: Long?, actual: Int, multiple: Boolean = false, replace: Boolean = false) {
        val root = folder.root.toPath().toRealPath()
        val cache = folder.newFolder("cache")
        val target = root.resolve("result.$extension").toFile()
        val previous = byteArrayOf(1, 2, 3)
        if (replace) target.writeBytes(previous)
        val data = ByteArray(actual) { it.toByte() }
        var reads = 0
        val source = object : OperationNode by LocalOperationNode(root, Files.write(root.resolve("item"), data)) {
            override val size = expected
            override fun openRead() = data.inputStream().also { reads++ }
        }
        val sources = buildList<OperationNode> {
            if (multiple) add(LocalOperationNode(root, Files.write(root.resolve("first"), previous)))
            add(source)
        }
        var verified = false
        var published = false
        val observer = object : OperationObserver {
            override fun fileStarted(name: String) {}
            override fun bytesProcessed(count: Long) {}
            override fun fileProcessed() {}
        }
        val result = runCatching {
            runBlocking {
                OperationCache(cache).withNewArchive(Compression.NORMAL, target.name, sources, observer, { verified = true }) {
                    published = true
                    it.openRead().use { input -> Files.copy(input, target.toPath(), REPLACE_EXISTING) }
                }
            }
        }
        assertEquals(1, reads)
        assertFalse(cache.walkTopDown().any { it.isFile })
        if (expected != null && actual.toLong() != expected) {
            val error = result.exceptionOrNull()
            assertTrue(error.toString(), error is IOException)
            assertEquals(appText(Msg.pc_archive_source_size_mismatch), error?.message)
            assertFalse(verified)
            assertFalse(published)
            if (replace) assertArrayEquals(previous, target.readBytes()) else assertFalse(target.exists())
        } else {
            result.getOrThrow()
            assertTrue(verified && published)
            runBlocking {
                requireNotNull(archiveFormat(target.name)).read(target) { tree, node ->
                    val entry = node(tree.at(listOf("item")), "item")
                    assertArrayEquals(data, entry.openRead().use { it.readBytes() })
                }
            }
        }
    }
}
