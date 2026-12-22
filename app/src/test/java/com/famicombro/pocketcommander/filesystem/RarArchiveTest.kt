package com.famicombro.pocketcommander.filesystem

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32

class RarArchiveTest {
    @get:Rule val temporary = TemporaryFolder()

    @Before fun hostLibrary() {
        assumeTrue("Build the desktop JNI target in build/rar-host-jni",
            System.getProperty("java.library.path").orEmpty().split(File.pathSeparator).any {
                File(it, System.mapLibraryName("pocketrar")).isFile
            })
    }

    private fun fixture(name: String) = temporary.newFile("$name.rar").apply {
        RarArchiveTest::class.java.getResourceAsStream("/rar/$name.rar")?.use { input -> outputStream().use { input.copyTo(it) } }
            ?: error("Missing fixture")
    }

    // Synthetic stored RAR4 records allow exact malformed paths and deterministic CRC failures.
    private fun stored(name: String, data: ByteArray, corrupt: Boolean = false): File {
        fun crc(bytes: ByteArray) = CRC32().apply { update(bytes) }.value.toInt()
        val out = ByteArrayOutputStream()
        fun header(type: Int, flags: Int, fields: ByteArray) {
            val body = ByteBuffer.allocate(5 + fields.size).order(ByteOrder.LITTLE_ENDIAN)
                .put(type.toByte()).putShort(flags.toShort()).putShort((7 + fields.size).toShort()).put(fields).array()
            val sum = crc(body)
            out.write(sum)
            out.write(sum ushr 8)
            out.write(body)
        }
        out.write(byteArrayOf(82, 97, 114, 33, 26, 7, 0))
        header(0x73, 0, ByteArray(6))
        val bytes = name.toByteArray()
        header(0x74, 0x8000, ByteBuffer.allocate(25 + bytes.size).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(data.size).putInt(data.size).put(2).putInt(crc(data) xor (if (corrupt) 1 else 0))
            .putInt(0).put(20).put(0x30).putShort(bytes.size.toShort()).putInt(32).put(bytes).array())
        out.write(data)
        header(0x7b, 0x4000, byteArrayOf())
        return temporary.newFile().apply { writeBytes(out.toByteArray()) }
    }

    @Test fun rar4FolderTransfer() = runBlocking {
        val data = ByteArray(220000) { it.toByte() }
        val file = stored("dir/item", data)
        val root = temporary.root.toPath().toRealPath()
        val target = temporary.newFolder().toPath().toRealPath()
        RarArchive.read(file) { tree, node ->
            FileOperations().copy(node(tree.at(listOf("dir")), "dir"), LocalOperationNode(root, target))
        }
        assertArrayEquals(data, target.resolve("dir/item").toFile().readBytes())
    }

    @Test fun rar5SolidSelectionRewindAndWholeArchive() = runBlocking {
        val file = fixture("multiple_files_solid")
        RarArchive.read(file) { tree, node ->
            assertEquals(4L, tree.fileCount)
            for (id in listOf(1, 3, 4, 2)) {
                val name = "test$id.bin"
                val expected = ByteBuffer.allocate(4096).order(ByteOrder.LITTLE_ENDIAN)
                for (k in 1..1024) expected.putInt(k * k - 3 * k + 1 + id)
                assertArrayEquals(expected.array(), node(tree.at(listOf(name)), name).openRead().use { it.readBytes() })
            }
        }
        ZipArchive.verify(file, format = RarArchive)
    }

    @Test fun emptyFileAndBrokenHeader() = runBlocking {
        val file = stored("empty", byteArrayOf())
        ZipArchive.verify(file, format = RarArchive)
        file.writeBytes(byteArrayOf(82, 97, 114, 33, 26, 7, 0, 0))
        assertTrue(runCatching { RarArchive.read(file) { _, _ -> fail() } }.exceptionOrNull() is IOException)
    }

    @Test fun badCrcNeverCommitsFile() = runBlocking {
        val file = stored("bad", ByteArray(80000), true)
        val root = temporary.root.toPath().toRealPath()
        val dest = temporary.newFolder()
        val result = runCatching {
            RarArchive.read(file) { tree, node ->
                FileOperations().copy(node(tree.at(listOf("bad")), "bad"), LocalOperationNode(root, dest.toPath().toRealPath()))
            }
        }
        assertTrue(result.isFailure)
        assertTrue(dest.list()!!.isEmpty())
    }

    @Test fun traversalAndEncryptedEntriesRejectedBeforeUse() = runBlocking {
        for (file in listOf(stored("../bad", byteArrayOf(1)), stored("sub/../../bad", byteArrayOf(2)),
            fixture("solid_encrypted"))) {
            assertTrue(runCatching { RarArchive.read(file) { _, _ -> fail() } }.exceptionOrNull() is IOException)
        }
    }

    @Test(timeout = 10000) fun cancellationCleansSnapshot() = runBlocking {
        val file = stored("data", ByteArray(2000000))
        val cache = temporary.newFolder()
        val job = launch {
            ZipArchive.withPrivateSnapshot(cache, file::inputStream, format = RarArchive) { tree, node ->
                node(tree.at(listOf("data")), "data").openRead().use {
                    copyArchiveBytes(it, ByteArrayOutputStream()) { cancel() }
                }
                fail()
            }
        }
        job.join()
        assertTrue(job.isCancelled)
        assertTrue(cache.list()!!.isEmpty())
    }
}
