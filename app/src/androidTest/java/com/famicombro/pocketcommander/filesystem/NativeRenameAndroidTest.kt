package com.famicombro.pocketcommander.filesystem

import android.system.Os
import android.system.OsConstants
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Path
import kotlin.concurrent.thread

@RunWith(AndroidJUnit4::class)
class NativeRenameAndroidTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun syscallMovesFilesAndNonemptyDirectoriesWithoutReplacingConcurrentTarget() = withTree { root ->
        val from = Files.createDirectory(root.resolve("from"))
        val to = Files.createDirectory(root.resolve("to"))
        val source = Files.write(from.resolve("имя-🎮.bin"), byteArrayOf(21))
        val expected = identity(source, to)
        val target = to.resolve("Имя-🎮.bin")
        assertFalse(Files.exists(target))
        thread {
            Files.write(target, byteArrayOf(34))
        }.join()
        assertEquals(OsConstants.EEXIST, move(source, target, expected))
        assertArrayEquals(byteArrayOf(21), Files.readAllBytes(source))
        assertArrayEquals(byteArrayOf(34), Files.readAllBytes(target))
        Files.delete(target)
        assertEquals(0, move(source, target, expected))
        assertFalse(Files.exists(source))
        assertArrayEquals(byteArrayOf(21), Files.readAllBytes(target))
        val caseOnly = to.resolve("имя-🎮.bin")
        assertEquals(0, move(target, caseOnly, identity(target, to)))
        assertFalse(Files.exists(target))
        val renamed = root.resolve("tree")
        assertEquals(0, move(to, renamed, identity(to, root)))
        assertTrue(Files.exists(renamed.resolve(caseOnly.fileName)))
    }

    @Test
    fun syscallRejectsReplacedObjectSymlinkParentAndDeniedDirectory() = withTree { root ->
        val file = Files.write(root.resolve("source"), byteArrayOf(21))
        val directory = Files.createDirectory(root.resolve("target"))
        val expected = identity(file, directory)
        val target = directory.resolve("result")
        Files.move(file, root.resolve("original"))
        Files.write(file, byteArrayOf(34))
        assertEquals(-OsConstants.ESTALE, move(file, target, expected))
        assertFalse(Files.exists(target))
        val current = identity(file, directory)
        val originalDirectory = Files.move(directory, root.resolve("old-target"))
        Os.symlink(originalDirectory.toString(), directory.toString())
        try {
            assertTrue(move(file, target, current) in setOf(-OsConstants.ELOOP, -OsConstants.ENOTDIR))
            assertFalse(Files.exists(originalDirectory.resolve("result")))
        } finally {
            Files.delete(directory)
        }
        Files.move(originalDirectory, directory)
        Os.chmod(directory.toString(), 0x140) // u=rx
        try {
            assertEquals(OsConstants.EACCES, move(file, target, identity(file, directory)))
            assertTrue(Files.exists(file))
            assertFalse(Files.exists(target))
        } finally {
            Os.chmod(directory.toString(), 0x1C0) // u=rwx
        }
    }

    @Test
    fun syscallReturnsCrossDeviceWithoutMovingTheSource() = withTree { root ->
        val base = context.getExternalFilesDir(null)?.canonicalFile?.toPath()
        assumeTrue(base != null)
        val to = Files.createTempDirectory(requireNotNull(base), "native-move-")
        try {
            val file = Files.write(root.resolve("source"), byteArrayOf(21))
            val expected = identity(file, to)
            assumeTrue(expected[0] != expected[2])
            assertEquals(OsConstants.EXDEV, move(file, to.resolve("target"), expected))
            assertTrue(Files.exists(file))
            assertFalse(Files.exists(to.resolve("target")))
        } finally {
            to.toFile().deleteRecursively()
        }
    }

    @Test
    fun sharedStorageUsesVerifiedRenameAndMoveWithoutCallingNative() = runBlocking {
        val base = context.getExternalFilesDir(null)?.canonicalFile?.toPath()
        assumeTrue(base != null)
        val root = Files.createTempDirectory(requireNotNull(base), "native-direct-").toRealPath()
        try {
            fun node(path: Path) = LocalOperationNode(root, path, volumeId = "primary")
            val storage = OperationStorage(context)
            val parent = node(root)
            val item = Files.write(root.resolve("sample (2).apk"), byteArrayOf(21))
            val uppercase = root.resolve("SAMPLE (2).apk")
            assertNull(node(item).trySystemMove(parent, uppercase.fileName.toString()) { _, _, _, _, _ ->
                error("Shared storage must bypass JNI before mutation")
            })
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
            var bytes = 0
            FileOperations().copy(node(renamed), node(folder), move = true, onBytes = { bytes += it })
            assertTrue(bytes > 0)
            assertFalse(Files.exists(renamed))
            storage.renameInDirectory(node(folder), parent, "renamed-folder")
            assertFalse(Files.exists(folder))
            assertArrayEquals(byteArrayOf(21), Files.readAllBytes(root.resolve("renamed-folder/renamed.apk")))
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun rejectedFlagAllowsFallbackOnlyWithUnchangedSourceAndKnownDestination() = runBlocking {
        withTree { root ->
            val from = Files.createDirectory(root.resolve("from"))
            val to = Files.createDirectory(root.resolve("to"))
            val source = Files.write(from.resolve("source"), byteArrayOf(21))
            val target = to.resolve("target")
            val item = LocalOperationNode(root, source, appPrivate = true)
            val folder = LocalOperationNode(root, to, appPrivate = true)
            val invalidArguments = NativeRename.move(from.toString(), "../source", to.toString(), "target",
                identity(source, to))
            assertEquals(-OsConstants.EINVAL, invalidArguments)
            assertTrue(runCatching {
                item.trySystemMove(folder, "target") { _, _, _, _, _ -> invalidArguments }
            }.isFailure)
            assertNull(item.trySystemMove(folder, "target") { _, _, _, _, _ -> OsConstants.EINVAL })
            // An occupied target remains a conflict if native support is unavailable.
            Files.write(target, byteArrayOf(13))
            assertNull(item.trySystemMove(folder, "target") { _, _, _, _, _ -> OsConstants.EOPNOTSUPP })
            assertArrayEquals(byteArrayOf(13), Files.readAllBytes(target))
            Files.delete(target)
            assertTrue(runCatching {
                item.trySystemMove(folder, "target") { _, _, _, _, _ ->
                    Files.write(target, byteArrayOf(34))
                    OsConstants.EINVAL
                }
            }.isFailure)
            assertArrayEquals(byteArrayOf(34), Files.readAllBytes(target))
            assertTrue(runCatching {
                item.trySystemMove(folder, "another") { _, _, _, _, _ ->
                    Files.write(source, byteArrayOf(55, 60))
                    OsConstants.EINVAL
                }
            }.isFailure)
            assertArrayEquals(byteArrayOf(55, 60), Files.readAllBytes(source))
            assertFalse(Files.exists(to.resolve("another")))
        }
    }

    private fun identity(file: Path, destination: Path): LongArray {
        val from = NativeRename.identity(file.parent.toString())
        val to = NativeRename.identity(destination.toString())
        val item = NativeRename.identity(file.toString())
        return longArrayOf(from[0], from[1], to[0], to[1], item[0], item[1], item[2])
    }

    private fun move(from: Path, to: Path, expected: LongArray): Int =
        NativeRename.move(from.parent.toString(), from.fileName.toString(),
            to.parent.toString(), to.fileName.toString(), expected)

    private inline fun withTree(test: (Path) -> Unit) {
        assertTrue(NativeRename.available)
        val root = Files.createTempDirectory(context.cacheDir.canonicalFile.toPath(), "native-move-")
        try {
            test(root)
        } finally {
            root.toFile().deleteRecursively()
        }
    }
}
