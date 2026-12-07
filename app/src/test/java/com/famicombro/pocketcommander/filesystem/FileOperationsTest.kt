package com.famicombro.pocketcommander.filesystem

import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.AccessDeniedException
import java.nio.file.attribute.FileTime

class FileOperationsTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun node(root: Path, name: String) = LocalOperationNode(root, root.resolve(name))

    @Test
    fun copiesAndMovesNestedDirectoriesAndReadsGroupSize() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        val source = Files.createDirectory(root.resolve("source"))
        val nested = Files.createDirectory(source.resolve("child"))
        Files.write(nested.resolve("sample"), byteArrayOf(1, 2, 3))
        Files.write(root.resolve("extra"), byteArrayOf(9))
        Files.createDirectory(root.resolve("copy"))
        Files.createDirectory(root.resolve("move"))
        val engine = FileOperations()
        val properties = engine.properties(listOf(node(root, "source"), node(root, "extra")))
        assertEquals(4L, properties.size)
        assertEquals(2L, properties.files)
        assertEquals(1L, properties.folders)
        assertFalse(properties.incomplete)
        engine.copy(node(root, "source"), node(root, "copy"), move = false)
        engine.copy(node(root, "source"), node(root, "move"), move = true)
        assertFalse(Files.exists(source))
        assertArrayEquals(byteArrayOf(1, 2, 3), Files.readAllBytes(root.resolve("copy/source/child/sample")))
        assertArrayEquals(byteArrayOf(1, 2, 3), Files.readAllBytes(root.resolve("move/source/child/sample")))
        engine.delete(node(root, "copy"))
        assertFalse(Files.exists(root.resolve("copy")))
        assertTrue(Files.exists(root.resolve("move")))
    }

    @Test
    fun propertiesKeepAccessibleTotalsWhenOneDirectoryCannotBeRead() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        val folder = Files.createDirectory(root.resolve("source"))
        val nested = Files.createDirectories(folder.resolve("one/two"))
        Files.write(nested.resolve("sample"), byteArrayOf(1, 2, 3))
        val blocked = Files.createDirectory(folder.resolve("blocked"))
        val blockedNode = object : OperationNode by LocalOperationNode(root, blocked) {
            override suspend fun propertyChildren(onSkipped: () -> Unit): List<OperationNode> =
                throw AccessDeniedException("blocked")
        }
        val source = object : OperationNode by node(root, "source") {
            override suspend fun propertyChildren(onSkipped: () -> Unit) =
                listOf(LocalOperationNode(root, folder.resolve("one")), blockedNode)
        }
        val properties = FileOperations().properties(listOf(source))
        assertEquals(3L, properties.size)
        assertEquals(1L, properties.files)
        assertEquals(3L, properties.folders)
        assertTrue(properties.incomplete)
        assertEquals(source.lastModified, properties.modified)
    }

    @Test
    fun propertiesPropagateCancellationBeforeReadingMoreChildren() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        val folder = Files.createDirectory(root.resolve("source"))
        val child = Files.write(folder.resolve("child"), byteArrayOf(1))
        var readChild = false
        val childNode = object : OperationNode by LocalOperationNode(root, child) {
            override val size: Long? get() { readChild = true; return 1 }
        }
        val scan = launch {
            val job = currentCoroutineContext().job
            val source = object : OperationNode by node(root, "source") {
                override suspend fun propertyChildren(onSkipped: () -> Unit): List<OperationNode> {
                    job.cancel()
                    return listOf(childNode)
                }
            }
            FileOperations().properties(listOf(source))
        }
        scan.join()
        assertTrue(scan.isCancelled)
        assertFalse(readChild)
    }

    @Test
    fun copyAndMovePreserveFileAndDirectoryModificationTimes() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        val source = Files.createDirectory(root.resolve("source"))
        val child = Files.write(source.resolve("child"), byteArrayOf(4))
        val fileTime = FileTime.fromMillis(1_750_000_000_000)
        val directoryTime = FileTime.fromMillis(1_750_000_300_000)
        Files.setLastModifiedTime(child, fileTime)
        Files.setLastModifiedTime(source, directoryTime)
        for (move in listOf(false, true)) {
            val destination = Files.createDirectory(root.resolve("dest-$move"))
            assertEquals(0, FileOperations().copy(node(root, "source"), LocalOperationNode(root, destination), move))
            val copied = destination.resolve("source")
            assertEquals(directoryTime, Files.getLastModifiedTime(copied))
            assertEquals(fileTime, Files.getLastModifiedTime(copied.resolve("child")))
        }
        assertFalse(Files.exists(source))
    }

    @Test
    fun aMetadataWriteFailureDoesNotRollBackVerifiedContent() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        val source = Files.write(root.resolve("source"), byteArrayOf(7))
        val target = Files.createDirectory(root.resolve("dest"))
        val destination = object : OperationNode by LocalOperationNode(root, target) {
            override fun create(name: String, directory: Boolean): OperationNode {
                val created = LocalOperationNode(root, target).create(name, directory)
                return object : OperationNode by created {
                    override fun setLastModified(value: Long): Boolean =
                        throw AccessDeniedException("timestamps unsupported")
                }
            }
        }
        assertEquals(1, FileOperations().copy(node(root, "source"), destination, move = true))
        assertArrayEquals(byteArrayOf(7), Files.readAllBytes(target.resolve("source")))
        assertFalse(Files.exists(source))
    }

    @Test
    fun collisionAndDeniedWritePreserveOriginalAndExistingDestination() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        val original = Files.write(root.resolve("sample"), byteArrayOf(4))
        val target = Files.createDirectory(root.resolve("dest"))
        val existing = Files.write(target.resolve("sample"), byteArrayOf(7))
        val engine = FileOperations()
        assertTrue(runCatching { engine.copy(node(root, "sample"), node(root, "dest"), move = true) }.isFailure)
        assertArrayEquals(byteArrayOf(4), Files.readAllBytes(original))
        assertArrayEquals(byteArrayOf(7), Files.readAllBytes(existing))
        val denied = LocalOperationNode(root, target, { write -> if (write) throw SecurityException("denied") })
        assertTrue(runCatching { engine.copy(node(root, "sample"), denied, move = true) }.exceptionOrNull() is SecurityException)
        assertTrue(Files.exists(original))
    }

    @Test
    fun cancellationCleansOnlyThePartialCopy() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        val original = Files.write(root.resolve("sample"), ByteArray(150_000) { 5 })
        val target = Files.createDirectory(root.resolve("dest"))
        val unrelated = Files.write(target.resolve("other"), byteArrayOf(7))
        coroutineScope {
            val child = launch {
                FileOperations().copy(node(root, "sample"), node(root, "dest"), move = true) { cancel() }
            }
            child.join()
            assertTrue(child.isCancelled)
        }
        assertEquals(150_000L, Files.size(original))
        assertFalse(Files.exists(target.resolve("sample")))
        assertTrue(Files.exists(unrelated))
    }

    @Test
    fun writeFailureDuringMoveLeavesTheOriginalAndRemovesTheNewFile() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        val sample = byteArrayOf(3, 5, 7)
        val original = Files.write(root.resolve("sample"), sample)
        val target = Files.createDirectory(root.resolve("dest"))
        val destination = object : OperationNode by node(root, "dest") {
            override fun create(name: String, directory: Boolean): OperationNode {
                val created = node(root, "dest").create(name, directory)
                return object : OperationNode by created {
                    override fun openWrite(): OutputStream = object : OutputStream() {
                        private val output = created.openWrite()
                        override fun write(value: Int) {
                            output.write(value)
                            throw IOException("Искусственная ошибка записи")
                        }
                        override fun close() = output.close()
                    }
                }
            }
        }
        val failure = runCatching { FileOperations().copy(node(root, "sample"), destination, move = true) }
        assertTrue(failure.exceptionOrNull() is IOException)
        assertArrayEquals(sample, Files.readAllBytes(original))
        assertFalse(Files.exists(target.resolve("sample")))
    }

    @Test
    fun rootTraversalAndSelfTransfersAreRejected() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        val source = Files.createDirectory(root.resolve("source"))
        val child = Files.createDirectory(source.resolve("child"))
        assertTrue(runCatching { validateLocalTransfer(source, child) }.exceptionOrNull() is IOException)
        validateLocalTransfer(source, root)
        assertTrue(runCatching { validateLocalTransfer(source, source) }.exceptionOrNull() is IOException)
        assertTrue(runCatching { node(root, "source").create("../outside", false) }.isFailure)
        assertTrue(runCatching { FileOperations().delete(LocalOperationNode(root, root)) }.exceptionOrNull() is SecurityException)
        assertTrue(Files.exists(child))
    }

    @Test
    fun siblingCopySkipsExistingNamesAndDoesNotRenameAMove() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        val source = Files.write(root.resolve("game.zip"), byteArrayOf(1))
        val reserved = Files.write(root.resolve("game (1).zip"), byteArrayOf(2))
        val directory = LocalOperationNode(root, root)
        val engine = FileOperations()
        engine.copy(node(root, "game.zip"), directory, move = false, sameParent = true)
        assertArrayEquals(byteArrayOf(1), Files.readAllBytes(root.resolve("game (2).zip")))
        assertArrayEquals(byteArrayOf(2), Files.readAllBytes(reserved))
        assertTrue(runCatching { engine.copy(node(root, "game.zip"), directory, move = true, sameParent = true) }.isFailure)
        assertTrue(Files.exists(source))
        assertFalse(Files.exists(root.resolve("game (3).zip")))
    }

    @Test
    fun recursiveDeletionRejectsSymbolicLinksBeforeDeletingAnything() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        val dir = Files.createDirectory(root.resolve("folder"))
        val keep = Files.write(dir.resolve("keep"), byteArrayOf(2))
        val target = Files.write(root.resolve("outside"), byteArrayOf(5))
        val link = runCatching { Files.createSymbolicLink(dir.resolve("link"), target) }
        org.junit.Assume.assumeNoException(link.exceptionOrNull())
        assertTrue(runCatching { FileOperations().delete(node(root, "folder")) }.isFailure)
        assertTrue(Files.exists(keep))
        assertTrue(Files.exists(target))
    }
}
