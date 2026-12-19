package com.famicombro.pocketcommander.filesystem

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DirectMoveAndroidTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun sharedStorageUsesStandardRenameAndMove() = runBlocking {
        val base = context.getExternalFilesDir(null)?.canonicalFile?.toPath()
        assumeTrue(base != null)
        val root = Files.createTempDirectory(requireNotNull(base), "native-direct-").toRealPath()
        try {
            fun node(path: Path) = LocalOperationNode(root, path, volumeId = "primary")
            val storage = OperationStorage(context)
            val parent = node(root)
            val item = Files.write(root.resolve("sample (2).apk"), byteArrayOf(21))
            val uppercase = root.resolve("SAMPLE (2).apk")
            storage.renameInDirectory(node(item), parent, uppercase.fileName.toString())
            assertTrue(parent.children().any { it.name == uppercase.fileName.toString() })
            assertFalse(parent.children().any { it.name == item.fileName.toString() })
            assertArrayEquals(byteArrayOf(21), Files.readAllBytes(uppercase))

            val occupied = Files.write(root.resolve("occupied.apk"), byteArrayOf(34))
            val conflict = runCatching { storage.renameInDirectory(node(uppercase), parent, "occupied.apk") }
            assertTrue(conflict.exceptionOrNull() is FileAlreadyExistsException)
            assertArrayEquals(byteArrayOf(34), Files.readAllBytes(occupied))
            assertArrayEquals(byteArrayOf(21), Files.readAllBytes(uppercase))
            if (!Files.exists(item)) {
                Files.write(item, byteArrayOf(55))
                val caseConflict = runCatching { storage.renameInDirectory(node(uppercase), parent, item.fileName.toString()) }
                assertTrue(caseConflict.exceptionOrNull() is FileAlreadyExistsException)
                assertArrayEquals(byteArrayOf(55), Files.readAllBytes(item))
                assertArrayEquals(byteArrayOf(21), Files.readAllBytes(uppercase))
            }

            val renamed = root.resolve("renamed.apk")
            storage.renameInDirectory(node(uppercase), parent, renamed.fileName.toString())
            assertFalse(Files.exists(uppercase))
            val folder = Files.createDirectory(root.resolve("folder"))
            FileOperations().copy(node(renamed), node(folder), TransferOptions(move = true), onBytes = { fail("Unexpected content copy") })
            assertFalse(Files.exists(renamed))
            storage.renameInDirectory(node(folder), parent, "renamed-folder")
            assertFalse(Files.exists(folder))
            assertArrayEquals(byteArrayOf(21), Files.readAllBytes(root.resolve("renamed-folder/renamed.apk")))
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun privateStorageRenamesAndMovesWithoutCopyingOnAndroid() = runBlocking {
        withTree { root ->
            fun node(path: Path) = LocalOperationNode(root, path, appPrivate = true)
            val sourceFolder = Files.createDirectory(root.resolve("source-folder"))
            val empty = Files.createDirectory(root.resolve("empty"))
            val destination = Files.createDirectory(root.resolve("destination"))
            Files.write(sourceFolder.resolve("sample"), byteArrayOf(21))
            val noCopy: (Int) -> Unit = { fail("Unexpected content copy") }
            val engine = FileOperations()
            engine.copy(node(empty), node(root), TransferOptions(move = true, targetName = "EMPTY"), onBytes = noCopy)
            engine.copy(node(sourceFolder.resolve("sample")), node(sourceFolder), TransferOptions(move = true, targetName = "SAMPLE"), onBytes = noCopy)
            engine.copy(node(sourceFolder), node(destination), TransferOptions(move = true), onBytes = noCopy)
            assertFalse(Files.exists(sourceFolder))
            assertTrue(Files.isDirectory(root.resolve("EMPTY")))
            assertArrayEquals(byteArrayOf(21), Files.readAllBytes(destination.resolve("source-folder/SAMPLE")))
        }
    }

    @Test
    fun parallelCopyOnAndroidPreservesTreeAndAggregatesProgress() = runBlocking {
        withTree { root ->
            val source = Files.createDirectory(root.resolve("source"))
            val destination = Files.createDirectory(root.resolve("destination"))
            repeat(40) { Files.write(source.resolve("$it.bin"), ByteArray(96 * 1024) { it.toByte() }) }
            val workers = java.util.concurrent.ConcurrentHashMap.newKeySet<Thread>()
            val reading = java.util.concurrent.CountDownLatch(2)
            val entered = java.util.concurrent.ConcurrentHashMap.newKeySet<Thread>()
            var bytes = 0L
            var files = 0
            val observer = object : OperationObserver {
                override fun fileStarted(name: String) { workers.add(Thread.currentThread()) }
                override fun bytesProcessed(count: Long) { bytes += count }
                override fun fileProcessed() { files++ }
            }
            val sourceNode = LocalOperationNode(root, source, access = {
                val thread = Thread.currentThread()
                if (thread in workers && entered.add(thread) && reading.count > 0) {
                    reading.countDown()
                    assertTrue("Two workers must overlap", reading.await(10, java.util.concurrent.TimeUnit.SECONDS))
                }
            })
            FileOperations().copy(sourceNode, LocalOperationNode(root, destination), observer = observer)
            assertEquals(0L, reading.count)
            assertEquals(40, files)
            assertEquals(40L * 96 * 1024, bytes)
            repeat(40) { assertArrayEquals(Files.readAllBytes(source.resolve("$it.bin")), Files.readAllBytes(destination.resolve("source/$it.bin"))) }
        }
    }
    @Test
    fun parallelSelectionRejectsInsufficientSpaceBeforeWriting() = runBlocking {
        val secondary = context.getExternalFilesDirs(null).drop(1).firstOrNull { it != null }
        assumeTrue(secondary != null)
        val destination = Files.createTempDirectory(requireNotNull(secondary).canonicalFile.toPath(), "direct-space-").toRealPath()
        try {
            withTree { root ->
                val free = destination.toFile().usableSpace
                assumeTrue(free in 1..(1024L * 1024 * 1024))
                val sources = List(2) { index ->
                    val path = root.resolve("large-$index")
                    java.io.RandomAccessFile(path.toFile(), "rw").use { it.setLength(free / 2 + 1024 * 1024) }
                    LocalOperationNode(root, path, appPrivate = true)
                }
                val observer = object : OperationObserver {
                    override fun fileStarted(name: String) { fail("Must reject before copying") }
                    override fun bytesProcessed(count: Long) { fail("Must reject before writing") }
                    override fun fileProcessed() {}
                }
                val error = runCatching {
                    FileOperations().copyDirectFiles(sources, LocalOperationNode(destination, destination, volumeId = "secondary"), observer) {}
                }.exceptionOrNull()
                assertTrue(error is java.io.IOException)
                assertEquals(0, destination.toFile().list().orEmpty().size)
                sources.forEach { assertEquals(free / 2 + 1024 * 1024, Files.size(it.path)) }
            }
        } finally {
            destination.toFile().deleteRecursively()
        }
    }
    private inline fun withTree(test: (Path) -> Unit) {
        val root = Files.createTempDirectory(context.cacheDir.canonicalFile.toPath(), "direct-move-")
        try {
            test(root)
        } finally {
            root.toFile().deleteRecursively()
        }
    }
}
