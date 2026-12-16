package com.famicombro.pocketcommander.filesystem

import android.system.Os
import android.system.OsConstants
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Path
import kotlin.concurrent.thread

@RunWith(AndroidJUnit4::class)
class NativeRenameAndroidTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun androidApiComparisonShowsOverwriteRiskWithoutLeavingFixtures() = runBlocking {
        withTree { root ->
            val unrelated = Files.writeString(root.resolve("unrelated"), "leave intact")
            var report = ""
            val observer = object : OperationObserver {
                override fun fileStarted(name: String) = Unit
                override fun bytesProcessed(count: Long) = Unit
                override fun fileProcessed() = Unit
            }
            DirectRenameBenchmark.run({ root }, RenameDiagnosticVolume.PRIVATE, false, observer) { report = it }
            fun scenario(method: String, test: String) =
                report.substringAfter("[$method $test]\n").substringBefore("\n[")
            for (method in listOf("OS_RENAME", "FILES_MOVE", "ATOMIC_MOVE", "FILE_RENAME_TO")) {
                assertTrue(report, scenario(method, "file").contains("moved=true"))
                assertTrue(report, scenario(method, "directory_0").contains("moved=true"))
                assertTrue(report, scenario(method, "directory_1000").contains("children=1000/1000"))
                reportBenchmarkTime(method, "directory_1000", scenario(method, "directory_1000"))
                assertTrue(report, scenario(method, "case_only").contains("moved=true"))
                assertTrue(report, scenario(method, "missing_source").contains("moved=false"))
                val contender = scenario(method, "concurrent_create")
                assertTrue(report, contender.contains("target_before=absent target_at_call=present"))
                assertTrue(report, contender.contains("incumbent_replaced=" + (method != "FILES_MOVE")))
            }
            assertFalse(report, report.contains("cleanup=INCOMPLETE"))
            assertFalse(report.contains(root.toString()))
            assertEquals("leave intact", Files.readString(unrelated))
            assertEquals(1L, Files.list(root).use { it.count() })
        }
    }

    @Test
    fun androidApiStressComparisonChecksTenThousandFilesAndLogicalOneGib() = runBlocking {
        withTree { root ->
            assumeTrue(root.toFile().usableSpace > (1L shl 30) + (64L shl 20))
            var report = ""
            val observer = object : OperationObserver {
                override fun fileStarted(name: String) = Unit
                override fun bytesProcessed(count: Long) = Unit
                override fun fileProcessed() = Unit
            }
            DirectRenameBenchmark.run({ root }, RenameDiagnosticVolume.PRIVATE, true, observer) { report = it }
            for (method in listOf("OS_RENAME", "FILES_MOVE", "ATOMIC_MOVE", "FILE_RENAME_TO")) {
                val tree = report.substringAfter("[$method directory_10000]\n").substringBefore("\n[")
                val large = report.substringAfter("[$method file_1gib]\n").substringBefore("\n[")
                assertTrue(report, tree.contains("children=10000/10000"))
                assertTrue(report, large.contains("moved=true") && large.contains("bytes=1073741824"))
                reportBenchmarkTime(method, "directory_10000", tree)
                reportBenchmarkTime(method, "file_1gib", large)
            }
            assertFalse(report, report.contains("cleanup=INCOMPLETE"))
            assertEquals(0L, Files.list(root).use { it.count() })
        }
    }

    private fun reportBenchmarkTime(method: String, test: String, result: String) {
        val duration = Regex("call_ns=([0-9]+)").find(result)?.groupValues?.get(1) ?: return
        android.util.Log.i("PocketRenameBenchmark", "$method $test call_ns=$duration")
    }

    @Test
    fun diagnosticReportSeparatesJniAndSyscallAndCleansOnlyItsFixtures() = runBlocking {
        withTree { root ->
            val untouched = Files.writeString(root.resolve("unrelated"), "unchanged")
            var report = ""
            val observer = object : OperationObserver {
                override fun fileStarted(name: String) = Unit
                override fun bytesProcessed(count: Long) = Unit
                override fun fileProcessed() = Unit
            }
            NativeRenameDiagnostics.run({ root }, RenameDiagnosticVolume.PRIVATE, observer) { report = it }
            assertTrue(report, report.contains("stage=COMPLETE jni_result=0"))
            assertTrue(report, report.contains("syscall=-1 syscall_errno=17(EEXIST"))
            assertTrue(report, report.contains("[directory_1000]"))
            assertTrue(report, report.contains("children=1000/1000"))
            assertTrue(report, report.contains("mode=after_preflight"))
            assertTrue(report, report.contains("competitor_created=true"))
            assertTrue(report, report.contains("check=CONFLICT_PRESERVED"))
            assertTrue(report, report.contains("cleanup=OK"))
            assertFalse(report.contains(root.toString()))
            assertEquals("unchanged", Files.readString(untouched))
            assertEquals(1L, Files.list(root).use { it.count() })

            val malformed = root.resolve("missing-parent/source")
            val failed = NativeRename.trace(malformed, root.resolve("target"), LongArray(7))
            assertEquals("FROM_PARENT", failed.stage)
            assertEquals(-OsConstants.ENOENT, failed.result)
            assertNull(failed.syscall)
            assertNull(failed.errno)
        }
    }

    @Test
    fun cancellingDiagnosticsStillPublishesPartialReportAndCleansFixtures() = runBlocking {
        withTree { root ->
            var report = ""
            val job = launch {
                val operation = coroutineContext[kotlinx.coroutines.Job]!!
                val observer = object : OperationObserver {
                    override fun fileStarted(name: String) = Unit
                    override fun bytesProcessed(count: Long) = Unit
                    override fun fileProcessed() { operation.cancel() }
                }
                NativeRenameDiagnostics.run({ root }, RenameDiagnosticVolume.PRIVATE, observer) { report = it }
            }
            job.join()
            assertTrue(job.isCancelled)
            assertTrue(report, report.contains("status=CANCELLED"))
            assertTrue(report, report.contains("cleanup=OK"))
            assertEquals(0L, Files.list(root).use { it.count() })
        }
    }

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
            FileOperations().copy(node(renamed), node(folder), move = true, onBytes = { fail("Unexpected content copy") })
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
            engine.copy(node(empty), node(root), move = true, targetName = "EMPTY", onBytes = noCopy)
            engine.copy(node(sourceFolder.resolve("sample")), node(sourceFolder), move = true,
                targetName = "SAMPLE", onBytes = noCopy)
            engine.copy(node(sourceFolder), node(destination), move = true, onBytes = noCopy)
            assertFalse(Files.exists(sourceFolder))
            assertTrue(Files.isDirectory(root.resolve("EMPTY")))
            assertArrayEquals(byteArrayOf(21), Files.readAllBytes(destination.resolve("source-folder/SAMPLE")))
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
