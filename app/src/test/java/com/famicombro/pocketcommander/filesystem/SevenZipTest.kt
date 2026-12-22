package com.famicombro.pocketcommander.filesystem

import kotlinx.coroutines.*
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files

class SevenZipTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun solidBlockSupportsForwardSkipsAndRewind() = runBlocking {
        // 7z a -ms=on -mtm=off -md=1m solid.7z a b c d (4000 copies of each letter).
        val file = temporary.newFile("solid.7z")
        file.writeBytes(java.util.Base64.getDecoder().decode(
            "N3q8ryccAAQioCmflQAAAAAAAAAgAAAAAAAAAGfi8sPgPn8APV0AMO/7v/6jsV7l+D+yqiZV+GhwQXAU+v9ObCs0LKAadZ6QW8OACFnxYsNzQbNwFa5T74hDykMV2bX1mhItLgAAAIEzB64P0jOAPUDAkNL/fW3lt+tkcDHKkLb9A53AvWyPJ4mK5HZ6Ni7gc8a99EuQp0aXF9G1w5cAuHLYb7D02LaxMTwspr9CHXQ2B4YcABcGRQEJUAAHCwEAASMDAQEFXQAQAAAMZgoBGbuLhAAA"
        ))
        SevenZipArchive.read(file) { tree, node ->
            for (name in listOf("a", "c", "d", "b", "c")) {
                val entry = tree.at(listOf(name))
                assertArrayEquals(name.repeat(4000).toByteArray(), node(entry, name).openRead().use { it.readBytes() })
            }
        }
    }

    @Test fun roundTripAndSelectiveRead() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        val src = Files.createDirectory(root.resolve("folder"))
        val data = ByteArray(150000) { it.toByte() }
        Files.write(src.resolve("one"), data)
        Files.createFile(src.resolve("empty"))
        Files.createDirectory(src.resolve("nested"))
        Files.write(src.resolve("nested/two"), byteArrayOf(42))
        for (level in Compression.entries) {
            val file = temporary.newFile("$level.7z")
            val dest = Files.createDirectory(root.resolve(level.name))
            SevenZipArchive.create(file, listOf(LocalOperationNode(root, src)), null, level)
            ZipArchive.verify(file, format = SevenZipArchive)
            ZipArchive.withPrivateSnapshot(root.toFile(), file::inputStream, format = SevenZipArchive) { tree, node ->
                val folder = tree.at(listOf("folder"))
                assertEquals(3L, folder.fileCount)
                val child = tree.at(listOf("folder", "nested", "two"))
                assertArrayEquals(byteArrayOf(42), node(child, "two").openRead().use { it.readBytes() })
                FileOperations().copy(node(folder, "folder"), LocalOperationNode(root, dest))
            }
            assertArrayEquals(data, Files.readAllBytes(dest.resolve("folder/one")))
            assertEquals(0L, Files.size(dest.resolve("folder/empty")))
            assertArrayEquals(byteArrayOf(42), Files.readAllBytes(dest.resolve("folder/nested/two")))
        }
    }

    @Test fun corruptionAndTruncationFailVerification() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        val source = Files.write(root.resolve("input"), ByteArray(300))
        val file = temporary.newFile("broken.7z")
        SevenZipArchive.create(file, listOf(LocalOperationNode(root, source)), null, Compression.NONE)
        RandomAccessFile(file, "rw").use { it.seek(32); it.write(1) }
        assertTrue(runCatching { ZipArchive.verify(file, format = SevenZipArchive) }.exceptionOrNull() is IOException)
        RandomAccessFile(file, "rw").use { it.setLength(17) }
        assertTrue(runCatching { ZipArchive.verify(file, format = SevenZipArchive) }.exceptionOrNull() is IOException)
    }

    @Test fun unsafePathsRejectedBeforeTransfer() = runBlocking {
        for (path in listOf("../escape", "/absolute", "a/../../b", "C:/bad", "a\\..\\b")) {
            val file = temporary.newFile()
            SevenZOutputFile(file).use {
                it.putArchiveEntry(SevenZArchiveEntry().apply { name = path })
                it.write(1)
                it.closeArchiveEntry()
            }
            assertTrue(runCatching { SevenZipArchive.read(file) { _, _ -> fail() } }.exceptionOrNull() is IOException)
        }
    }

    @Test fun cancellationPreservesSourceAndCleansSnapshot() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        val bytes = ByteArray(300000)
        val src = Files.write(root.resolve("data"), bytes)
        val file = temporary.newFile("cancel.7z")
        SevenZipArchive.create(file, listOf(LocalOperationNode(root, src)), null, Compression.NORMAL)
        val cache = temporary.newFolder()
        val job = launch {
            ZipArchive.withPrivateSnapshot(cache, file::inputStream, format = SevenZipArchive) { tree, node ->
                node(tree.at(listOf("data")), "data").openRead().use { input ->
                    copyArchiveBytes(input, java.io.ByteArrayOutputStream()) { cancel() }
                }
                fail()
            }
        }
        job.join()
        assertTrue(job.isCancelled)
        assertTrue(cache.list()!!.isEmpty())
        assertArrayEquals(bytes, Files.readAllBytes(src))
    }
}
