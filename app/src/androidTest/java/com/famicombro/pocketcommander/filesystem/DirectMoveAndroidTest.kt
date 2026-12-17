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

    private inline fun withTree(test: (Path) -> Unit) {
        val root = Files.createTempDirectory(context.cacheDir.canonicalFile.toPath(), "direct-move-")
        try {
            test(root)
        } finally {
            root.toFile().deleteRecursively()
        }
    }
}
