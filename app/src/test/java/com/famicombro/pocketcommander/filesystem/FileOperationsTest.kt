package com.famicombro.pocketcommander.filesystem

import com.famicombro.pocketcommander.R.string as Msg
import com.famicombro.pocketcommander.appText

import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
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
    fun parallelSelectionStopsForNewConflictAfterJoiningWorkers() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        val destination = Files.createDirectory(root.resolve("destination"))
        Files.write(root.resolve("first"), byteArrayOf(1))
        Files.write(root.resolve("second"), byteArrayOf(2))
        val completed = mutableListOf<Int>()
        val observer = object : OperationObserver {
            override fun copyingStarted(files: Long, bytes: Long?) {
                Files.write(destination.resolve("second"), byteArrayOf(3))
            }
            override fun fileStarted(name: String) {}
            override fun bytesProcessed(count: Long) {}
            override fun fileProcessed() {}
        }
        val handled = FileOperations().copyDirectFiles(listOf(node(root, "first"), node(root, "second")),
            node(root, "destination"), observer) { completed.add(it) }
        assertFalse(handled)
        assertEquals(listOf(0), completed)
        assertArrayEquals(byteArrayOf(1), Files.readAllBytes(destination.resolve("first")))
        assertArrayEquals(byteArrayOf(3), Files.readAllBytes(destination.resolve("second")))
        assertArrayEquals(byteArrayOf(2), Files.readAllBytes(root.resolve("second")))
    }
    @Test
    fun parallelSelectionStopsOnLostAccessAndCleansOnlyIncompleteTargets() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        val destination = Files.createDirectory(root.resolve("destination"))
        Files.write(destination.resolve("unrelated"), byteArrayOf(99))
        val started = java.util.concurrent.atomic.AtomicInteger()
        val lost = java.util.concurrent.atomic.AtomicBoolean()
        val sources = List(12) { index ->
            val path = Files.write(root.resolve("$index.bin"), ByteArray(512 * 1024) { index.toByte() })
            LocalOperationNode(root, path, access = {
                if (started.get() >= 2 && lost.compareAndSet(false, true)) throw VolumeUnavailableException()
            })
        }
        val completed = mutableSetOf<Int>()
        val observer = object : OperationObserver {
            override fun fileStarted(name: String) { started.incrementAndGet() }
            override fun bytesProcessed(count: Long) {}
            override fun fileProcessed() {}
        }
        val error = runCatching {
            FileOperations().copyDirectFiles(sources, node(root, "destination"), observer) { completed.add(it) }
        }.exceptionOrNull()
        assertTrue(lost.get())
        assertTrue(error is VolumeUnavailableException)
        assertArrayEquals(byteArrayOf(99), Files.readAllBytes(destination.resolve("unrelated")))
        for (index in sources.indices) {
            val original = Files.readAllBytes(root.resolve("$index.bin"))
            assertEquals(512 * 1024, original.size)
            val copied = destination.resolve("$index.bin")
            if (index in completed) assertArrayEquals(original, Files.readAllBytes(copied))
            else assertFalse(Files.exists(copied))
        }
    }
    @Test
    fun workerBuffersAreReusedAndIndependent() = runBlocking {
        val workers = List(2) { FileOperations.WorkerBuffer() }
        val bothReady = kotlinx.coroutines.channels.Channel<Unit>(2)
        val proceed = kotlinx.coroutines.CompletableDeferred<Unit>()
        coroutineScope {
            workers.forEachIndexed { index, worker ->
                launch(kotlinx.coroutines.Dispatchers.Default) {
                    val bytes = worker.bytes
                    bytes.fill(index.toByte())
                    bothReady.send(Unit)
                    proceed.await()
                    assertSame(bytes, worker.bytes)
                    assertTrue(bytes.all { it == index.toByte() })
                }
            }
            repeat(2) { bothReady.receive() }
            proceed.complete(Unit)
        }
        assertNotSame(workers.first().bytes, workers.last().bytes)
    }

    @Test
    fun parallelDirectTreeCountsEachFileAndByteOnce() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        val source = Files.createDirectory(root.resolve("source"))
        val nested = Files.createDirectory(source.resolve("nested"))
        val destination = Files.createDirectory(root.resolve("destination"))
        repeat(24) { index ->
            Files.write((if (index % 2 == 0) source else nested).resolve("$index.bin"),
                ByteArray(150_000) { (it + index).toByte() })
        }
        var bytes = 0L
        var files = 0
        val observer = object : OperationObserver {
            override fun fileStarted(name: String) {}
            override fun bytesProcessed(count: Long) { bytes += count }
            override fun fileProcessed() { files++ }
        }
        FileOperations().copy(node(root, "source"), node(root, "destination"), observer = observer)
        assertEquals(24, files)
        assertEquals(24 * 150_000L, bytes)
        repeat(24) {
            val relative = if (it % 2 == 0) "$it.bin" else "nested/$it.bin"
            assertArrayEquals(Files.readAllBytes(source.resolve(relative)), Files.readAllBytes(destination.resolve("source/$relative")))
        }
    }

    @Test
    fun parallelSelectionConflictFallsBackBeforeCreatingAnything() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        val destination = Files.createDirectory(root.resolve("destination"))
        Files.write(root.resolve("first"), byteArrayOf(1))
        Files.write(root.resolve("second"), byteArrayOf(2))
        Files.write(destination.resolve("second"), byteArrayOf(3))
        val observer = object : OperationObserver {
            override fun fileStarted(name: String) {}
            override fun bytesProcessed(count: Long) {}
            override fun fileProcessed() {}
        }
        val handled = FileOperations().copyDirectFiles(listOf(node(root, "first"), node(root, "second")),
            node(root, "destination"), observer) { fail("Unexpected completion") }
        assertFalse(handled)
        assertFalse(Files.exists(destination.resolve("first")))
        assertArrayEquals(byteArrayOf(3), Files.readAllBytes(destination.resolve("second")))
    }

    @Test
    fun parallelSelectionCancellationRetainsCompletedFilesAndNeverDeletesSources() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        val destination = Files.createDirectory(root.resolve("destination"))
        val sources = List(12) { index ->
            Files.write(root.resolve("$index.bin"), ByteArray(512 * 1024) { index.toByte() })
            node(root, "$index.bin")
        }
        val completed = mutableSetOf<Int>()
        coroutineScope {
            val job = launch {
                val operation = currentCoroutineContext().job
                val observer = object : OperationObserver {
                    override fun fileStarted(name: String) {}
                    override fun bytesProcessed(count: Long) {}
                    override fun fileProcessed() {}
                }
                FileOperations().copyDirectFiles(sources, node(root, "destination"), observer) {
                    completed.add(it)
                    operation.cancel()
                }
            }
            job.join()
            assertTrue(job.isCancelled)
        }
        assertTrue(completed.isNotEmpty())
        for (index in sources.indices) {
            val original = Files.readAllBytes(root.resolve("$index.bin"))
            assertEquals(512 * 1024, original.size)
            val copied = destination.resolve("$index.bin")
            if (index in completed) assertArrayEquals(original, Files.readAllBytes(copied))
            else assertFalse(Files.exists(copied))
        }
    }
    @Test
    fun standardCopyReadsOnceAndMoveStillVerifiesBothFiles() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        Files.createDirectory(root.resolve("dest"))
        for (move in listOf(false, true)) {
            val name = if (move) "move" else "copy"
            val data = ByteArray(150_000) { 5 }
            val original = Files.write(root.resolve(name), data)
            val source = node(root, name)
            val destination = node(root, "dest")
            var sourceReads = 0
            var destinationReads = 0
            val countedSource = object : OperationNode by source {
                override fun openRead() = source.openRead().also { sourceReads++ }
                override fun deleteEmpty() {
                    assertEquals(2, sourceReads)
                    assertEquals(1, destinationReads)
                    source.deleteEmpty()
                }
            }
            val countedDestination = object : OperationNode by destination {
                override fun create(name: String, directory: Boolean): OperationNode {
                    val created = destination.create(name, directory)
                    return object : OperationNode by created {
                        override fun openRead() = created.openRead().also { destinationReads++ }
                    }
                }
            }
            FileOperations().copy(countedSource, countedDestination, TransferOptions(move = move))
            assertEquals(if (move) 2 else 1, sourceReads)
            assertEquals(if (move) 1 else 0, destinationReads)
            assertEquals(!move, Files.exists(original))
            assertArrayEquals(data, Files.readAllBytes(root.resolve("dest").resolve(name)))
        }
    }

    @Test
    fun standardCopyRejectsTruncatedOutputAndKeepsSource() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        val original = Files.write(root.resolve("sample"), byteArrayOf(1, 2, 3))
        val destination = Files.createDirectory(root.resolve("dest"))
        val folder = node(root, "dest")
        val intercepted = object : OperationNode by folder {
            override fun create(name: String, directory: Boolean): OperationNode {
                val created = folder.create(name, directory)
                return object : OperationNode by created {
                    override fun openWrite(): java.io.OutputStream = object : java.io.FilterOutputStream(created.openWrite()) {
                        override fun write(buffer: ByteArray, offset: Int, length: Int) {
                            out.write(buffer, offset, length - 1)
                        }
                    }
                }
            }
        }
        val failure = runCatching { FileOperations().copy(node(root, "sample"), intercepted) }.exceptionOrNull()
        assertEquals(appText(Msg.pc_copy_size_mismatch), failure?.message)
        assertArrayEquals(byteArrayOf(1, 2, 3), Files.readAllBytes(original))
        assertFalse(Files.exists(destination.resolve("sample")))
    }

    @Test
    fun standardCopyRejectsObservedChangeOfSourceAndRemovesOnlyNewTarget() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        val original = Files.write(root.resolve("sample"), byteArrayOf(1, 2, 3))
        val destination = Files.createDirectory(root.resolve("dest"))
        val source = node(root, "sample")
        val intercepted = object : OperationNode by source {
            override fun openRead(): java.io.InputStream = object : java.io.FilterInputStream(source.openRead()) {
                override fun close() {
                    super.close()
                    Files.write(original, byteArrayOf(4, 5, 6, 7))
                }
            }
        }
        assertTrue(runCatching { FileOperations().copy(intercepted, node(root, "dest")) }.exceptionOrNull() is IOException)
        assertArrayEquals(byteArrayOf(4, 5, 6, 7), Files.readAllBytes(original))
        assertFalse(Files.exists(destination.resolve("sample")))
    }

    @Test
    fun singleFileMoveRejectsChangedSourceWithIdenticalSizeAndMtimeOrCorruptedCopy() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        val target = Files.createDirectory(root.resolve("dest")).resolve("sample")
        val original = root.resolve("sample")
        for (corruptDestination in listOf(false, true)) {
            Files.write(original, byteArrayOf(1, 2, 3))
            val modified = Files.getLastModifiedTime(original)
            val destination = node(root, "dest")
            val intercepted = object : OperationNode by destination {
                override fun create(name: String, directory: Boolean): OperationNode {
                    val created = destination.create(name, directory)
                    return object : OperationNode by created {
                        override fun openRead(): java.io.InputStream {
                            val changed = if (corruptDestination) target else original
                            Files.write(changed, byteArrayOf(3, 2, 1))
                            if (!corruptDestination) Files.setLastModifiedTime(original, modified)
                            return created.openRead()
                        }
                    }
                }
            }
            val error = runCatching { FileOperations().copy(node(root, "sample"), intercepted, TransferOptions(move = true)) }
            assertEquals(appText(Msg.pc_file_content_verification_failed), error.exceptionOrNull()?.message)
            val expected = if (corruptDestination) byteArrayOf(1, 2, 3) else byteArrayOf(3, 2, 1)
            assertArrayEquals(expected, Files.readAllBytes(original))
            assertFalse(Files.exists(target))
        }
    }

    @Test
    fun cancelDuringFinalSourceCheckKeepsTheOriginal() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        val original = Files.write(root.resolve("sample"), byteArrayOf(1, 2, 3))
        val destination = Files.createDirectory(root.resolve("dest"))
        var sourceReads = 0
        coroutineScope {
            val transfer = launch {
                val source = node(root, "sample")
                val intercepted = object : OperationNode by source {
                    override fun openRead(): java.io.InputStream {
                        if (++sourceReads == 2) {
                            assertArrayEquals(byteArrayOf(1, 2, 3), Files.readAllBytes(destination.resolve("sample")))
                            this@launch.cancel()
                        }
                        return source.openRead()
                    }
                }
                FileOperations().copy(intercepted, node(root, "dest"), TransferOptions(move = true))
            }
            transfer.join()
            assertTrue(transfer.isCancelled)
        }
        assertEquals(2, sourceReads)
        assertArrayEquals(byteArrayOf(1, 2, 3), Files.readAllBytes(original))
        assertFalse(Files.exists(destination.resolve("sample")))
    }

    @Test
    fun cancelDuringMoveRemovalStopsBeforeDeletingTheNextFile() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        val original = Files.createDirectory(root.resolve("source"))
        val destination = Files.createDirectory(root.resolve("dest"))
        Files.writeString(original.resolve("first"), "first")
        Files.writeString(original.resolve("second"), "second")
        coroutineScope {
            val transfer = launch {
                val source = node(root, "source")
                val intercepted = object : OperationNode by source {
                    override fun children(): List<OperationNode> = source.children().sortedBy { it.name }.map { child ->
                        object : OperationNode by child {
                            override fun deleteEmpty() {
                                child.deleteEmpty()
                                this@launch.cancel()
                            }
                        }
                    }
                }
                FileOperations().copy(intercepted, node(root, "dest"), TransferOptions(move = true))
            }
            transfer.join()
            assertTrue(transfer.isCancelled)
        }
        assertFalse(Files.exists(original.resolve("first")))
        assertEquals("second", Files.readString(original.resolve("second")))
        assertEquals("first", Files.readString(destination.resolve("source/first")))
        assertEquals("second", Files.readString(destination.resolve("source/second")))
    }

    @Test
    fun privateRenameAndDirectoryMoveTransferNoFileBytes() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        val tree = Files.createDirectory(root.resolve("tree"))
        val target = Files.createDirectory(root.resolve("target"))
        val payload = byteArrayOf(21, 34)
        Files.write(tree.resolve("old.bin"), payload)
        val engine = FileOperations()
        fun owned(path: Path) = LocalOperationNode(root, path, appPrivate = true)
        val noCopy: (Int) -> Unit = { fail("Unexpected content copy") }
        var completed: OperationNode? = null
        engine.copy(owned(tree.resolve("old.bin")), owned(tree), TransferOptions(move = true, targetName = "new.bin"),
            onBytes = noCopy)
        engine.copy(owned(tree), owned(target), TransferOptions(move = true), onBytes = noCopy, onCompleted = { completed = it })
        assertEquals(target.resolve("tree"), completed?.identity)
        assertFalse(Files.exists(tree))
        assertFalse(Files.exists(target.resolve("tree/old.bin")))
        assertArrayEquals(payload, Files.readAllBytes(target.resolve("tree/new.bin")))
    }

    @Test
    fun privateMoveChecksConflictsAccessAndContainmentBeforeMutation() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        val tree = Files.createDirectory(root.resolve("tree"))
        val nested = Files.createDirectory(tree.resolve("nested"))
        val source = Files.write(tree.resolve("source"), byteArrayOf(1))
        val existing = Files.write(root.resolve("source"), byteArrayOf(2))
        fun owned(path: Path) = LocalOperationNode(root, path, appPrivate = true)
        assertNull(owned(source).tryDirectMove(owned(root), "source") { _, _ -> fail("Existing target") })
        assertTrue(runCatching { owned(tree).tryDirectMove(owned(nested), "tree") }.exceptionOrNull() is IOException)
        val denied = LocalOperationNode(root, root, { if (it) throw AccessDeniedException("destination") },
            appPrivate = true)
        assertTrue(runCatching { owned(source).tryDirectMove(denied, "target") }.exceptionOrNull() is AccessDeniedException)
        val unavailable = owned(source)
        Files.delete(source)
        assertTrue(runCatching { unavailable.tryDirectMove(owned(root), "target") }.exceptionOrNull() is IOException)
        assertArrayEquals(byteArrayOf(2), Files.readAllBytes(existing))
        assertFalse(Files.exists(root.resolve("target")))
    }

    @Test
    fun privateMoveDoesNotRetryAnAmbiguousFailure() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        val source = Files.write(root.resolve("source"), byteArrayOf(21))
        val target = root.resolve("target")
        val item = LocalOperationNode(root, source, appPrivate = true)
        val directory = LocalOperationNode(root, root, appPrivate = true)
        val denied = runCatching { item.tryDirectMove(directory, "target") { _, _ -> throw IOException("Move denied") } }
        assertEquals("Move denied", denied.exceptionOrNull()?.message)
        assertTrue(Files.exists(source))
        assertFalse(Files.exists(target))
        val error = runCatching {
            item.tryDirectMove(directory, "target") { from, to ->
                Files.move(from, to)
                throw IOException("Uncertain syscall result")
            }
        }
        assertEquals("Uncertain syscall result", error.exceptionOrNull()?.message)
        assertFalse(Files.exists(source))
        assertArrayEquals(byteArrayOf(21), Files.readAllBytes(target))
    }

    @Test
    fun moveAcrossPrivateRootsUsesVerifiedCopy() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        val first = Files.createDirectory(root.resolve("first"))
        val second = Files.createDirectory(root.resolve("second"))
        val payload = byteArrayOf(21, 34)
        val source = Files.write(first.resolve("test"), payload)
        var transferred = 0
        FileOperations().copy(LocalOperationNode(first, source, appPrivate = true),
            LocalOperationNode(second, second, appPrivate = true), TransferOptions(move = true),
            onBytes = { transferred += it })
        assertEquals(payload.size, transferred)
        assertFalse(Files.exists(source))
        assertArrayEquals(payload, Files.readAllBytes(second.resolve("test")))
    }

    @Test
    fun sharedVolumeRenamesFileAndMovesLargeTreesWithoutCopying() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        val destination = Files.createDirectory(root.resolve("destination"))
        fun shared(path: Path) = LocalOperationNode(root, path, sharedVolume = true)
        val engine = FileOperations()
        val noCopy: (Int) -> Unit = { fail("Unexpected content copy") }
        val original = Files.write(root.resolve("original.bin"), byteArrayOf(21, 34))
        engine.copy(shared(original), shared(root), TransferOptions(move = true, targetName = "renamed.bin"), onBytes = noCopy)
        assertFalse(Files.exists(original))
        assertArrayEquals(byteArrayOf(21, 34), Files.readAllBytes(root.resolve("renamed.bin")))
        for (size in listOf(1_000, 10_000)) {
            val source = Files.createDirectory(root.resolve("source-$size"))
            repeat(size) { Files.createFile(source.resolve("entry-$it")) }
            Files.write(source.resolve("entry-0"), byteArrayOf(55))
            val name = "renamed-$size"
            engine.copy(shared(source), shared(root), TransferOptions(move = true, targetName = name), onBytes = noCopy)
            assertFalse(Files.exists(source))
            engine.copy(shared(root.resolve(name)), shared(destination), TransferOptions(move = true), onBytes = noCopy)
            assertFalse(Files.exists(root.resolve(name)))
            assertEquals(size.toLong(), Files.list(destination.resolve(name)).use { it.count() })
            assertArrayEquals(byteArrayOf(55), Files.readAllBytes(destination.resolve("$name/entry-0")))
        }
    }

    @Test
    fun sharedVolumeConflictsAndUncertainFailuresDoNotReplaceOrRetry() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        fun shared(path: Path) = LocalOperationNode(root, path, volumeId = "primary")
        val source = Files.write(root.resolve("source"), byteArrayOf(1))
        val occupied = Files.write(root.resolve("occupied"), byteArrayOf(2))
        val conflict = runCatching {
            FileOperations().copy(shared(source), shared(root), TransferOptions(move = true, targetName = "occupied"))
        }
        assertTrue(conflict.exceptionOrNull() is java.nio.file.FileAlreadyExistsException)
        assertArrayEquals(byteArrayOf(1), Files.readAllBytes(source))
        assertArrayEquals(byteArrayOf(2), Files.readAllBytes(occupied))
        val failure = IOException("Uncertain move")
        assertSame(failure, runCatching {
            shared(source).tryDirectMove(shared(root), "new") { _, _ -> throw failure }
        }.exceptionOrNull())
        assertTrue(Files.exists(source))
        assertFalse(Files.exists(root.resolve("new")))
    }

    @Test
    fun distinctSharedVolumesUseVerifiedCopy() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        val first = Files.createDirectory(root.resolve("first"))
        val second = Files.createDirectory(root.resolve("second"))
        val payload = byteArrayOf(21, 34)
        val source = Files.write(first.resolve("sample"), payload)
        var transferred = 0
        FileOperations().copy(LocalOperationNode(first, source, volumeId = "primary"),
            LocalOperationNode(second, second, volumeId = "card"), TransferOptions(move = true), onBytes = { transferred += it })
        assertEquals(payload.size, transferred)
        assertFalse(Files.exists(source))
        assertArrayEquals(payload, Files.readAllBytes(second.resolve("sample")))
    }

    @Test fun directRenamePreservesExactRequestedName() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        val original = "sample.pce · additional text"
        val requested = "Тест_".repeat(12) + ".PcE"
        Files.write(root.resolve(original), byteArrayOf(42))
        val directory = LocalOperationNode(root, root)
        val source = directory.children().single()
        assertEquals(original, source.name)
        FileOperations().copy(source, directory, TransferOptions(move = true, targetName = requested))
        assertEquals(requested, directory.children().single().name)
        assertArrayEquals(byteArrayOf(42), Files.readAllBytes(root.resolve(requested)))
    }

    @Test
    fun namedMoveRejectsConflictsAndFolderCreationHonorsWriteAccess() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        val original = Files.write(root.resolve("old.txt"), byteArrayOf(1))
        val existing = Files.write(root.resolve("new.txt"), byteArrayOf(2))
        val directory = LocalOperationNode(root, root)
        val result = runCatching { FileOperations().copy(node(root, "old.txt"), directory, TransferOptions(move = true, targetName = "new.txt")) }
        assertTrue(result.exceptionOrNull() is java.nio.file.FileAlreadyExistsException)
        assertArrayEquals(byteArrayOf(1), Files.readAllBytes(original))
        assertArrayEquals(byteArrayOf(2), Files.readAllBytes(existing))
        val readOnly = LocalOperationNode(root, root, { if (it) throw SecurityException() })
        assertTrue(runCatching { readOnly.create("folder", true) }.exceptionOrNull() is SecurityException)
        assertFalse(Files.exists(root.resolve("folder")))
        for (name in listOf("", " ", ".", "..", "a/b", "a\\b", "a\u0000b")) {
            assertTrue(runCatching { validateOperationName(name) }.isFailure)
        }
    }

    @Test
    fun copiesAndMovesNestedDirectoriesAndReadsGroupSize() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        val source = Files.createDirectory(root.resolve("source"))
        val nested = Files.createDirectory(source.resolve(".child"))
        Files.write(nested.resolve(".sample"), byteArrayOf(1, 2, 3))
        Files.write(root.resolve("extra"), byteArrayOf(9))
        Files.createDirectory(root.resolve("copy"))
        Files.createDirectory(root.resolve("move"))
        val engine = FileOperations()
        val properties = engine.properties(listOf(node(root, "source"), node(root, "extra")))
        assertEquals(4L, properties.size)
        assertEquals(2L, properties.files)
        assertEquals(1L, properties.folders)
        assertFalse(properties.incomplete)
        var files = 0L
        var bytes = 0L
        var size: Long? = null
        var currentName = ""
        val observer = object : OperationObserver {
            override fun fileStarted(name: String) { currentName = name }
            override fun bytesProcessed(count: Long) { bytes += count }
            override fun fileProcessed() { files++ }
            override fun discoveredTotals(files: Long, bytes: Long?) {
                assertEquals(1L, files)
                size = bytes
            }
        }
        engine.copy(node(root, "source"), node(root, "copy"), TransferOptions(reportTreeTotals = true), observer = observer)
        assertEquals(1L, files)
        assertEquals(3L, bytes)
        assertEquals(3L, size)
        assertEquals(".sample", currentName)
        engine.copy(node(root, "source"), node(root, "move"), TransferOptions(move = true))
        assertFalse(Files.exists(source))
        assertArrayEquals(byteArrayOf(1, 2, 3), Files.readAllBytes(root.resolve("copy/source/.child/.sample")))
        assertArrayEquals(byteArrayOf(1, 2, 3), Files.readAllBytes(root.resolve("move/source/.child/.sample")))
        engine.delete(node(root, "copy"))
        assertFalse(Files.exists(root.resolve("copy")))
        assertTrue(Files.exists(root.resolve("move")))
    }

    @Test
    fun largeDirectoryPropertiesAndDeletionReuseThePreparationPass() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        val dir = Files.createDirectories(root.resolve("source/nested"))
        repeat(1_000) { Files.write(dir.resolve("file-$it"), byteArrayOf(1, 2)) }
        val source = node(root, "source")
        val operations = FileOperations()
        val properties = operations.properties(listOf(source))
        assertEquals(1_000L, properties.files)
        assertEquals(2_000L, properties.size)
        assertEquals(1L, properties.folders)
        assertFalse(properties.incomplete)
        var prepared = false
        var removed = 0L
        val observer = object : OperationObserver {
            override fun fileStarted(name: String) { assertTrue(prepared) }
            override fun bytesProcessed(count: Long) = Unit
            override fun fileProcessed() { removed++ }
            override fun discoveredTotals(files: Long, bytes: Long?) { assertEquals(properties.files, files) }
            override fun deletionPrepared() { prepared = true }
        }
        operations.delete(source, observer, reportTreeTotals = true)
        assertEquals(properties.files, removed)
        assertFalse(Files.exists(root.resolve("source")))
    }

    @Test
    fun preparedDirectDeletionRejectsAReplacementBeforeDeletingIt() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        val folder = Files.createDirectory(root.resolve("folder"))
        val item = Files.writeString(folder.resolve("file"), "original")
        org.junit.Assume.assumeNotNull(Files.readAttributes(item,
            java.nio.file.attribute.BasicFileAttributes::class.java).fileKey())
        val original = root.resolve("saved")
        val observer = object : OperationObserver {
            override fun fileStarted(name: String) = Unit
            override fun bytesProcessed(count: Long) = Unit
            override fun fileProcessed() = Unit
            override fun deletionPrepared() {
                Files.move(item, original)
                Files.writeString(item, "replacement")
            }
        }
        val result = runCatching { FileOperations().delete(node(root, "folder"), observer) }
        assertTrue(result.exceptionOrNull() is IOException)
        assertEquals("replacement", Files.readString(item))
        assertEquals("original", Files.readString(original))
    }

    @Test
    fun propertiesKeepAccessibleTotalsWhenOneDirectoryCannotBeRead() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        val folder = Files.createDirectory(root.resolve("source"))
        val nested = Files.createDirectories(folder.resolve("one/two"))
        Files.write(nested.resolve("sample"), byteArrayOf(1, 2, 3))
        val blocked = Files.createDirectory(folder.resolve("blocked"))
        val blockedNode = object : OperationNode by LocalOperationNode(root, blocked) {
            override suspend fun visitPropertyChildren(onSkipped: () -> Unit, visit: suspend (OperationNode?, PropertyInfo) -> Unit) =
                throw AccessDeniedException("blocked")
        }
        val source = object : OperationNode by node(root, "source") {
            override suspend fun visitPropertyChildren(onSkipped: () -> Unit, visit: suspend (OperationNode?, PropertyInfo) -> Unit) {
                visit(LocalOperationNode(root, folder.resolve("one")), PropertyInfo(true))
                visit(blockedNode, PropertyInfo(true))
            }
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
                override suspend fun visitPropertyChildren(onSkipped: () -> Unit, visit: suspend (OperationNode?, PropertyInfo) -> Unit) {
                    job.cancel()
                    currentCoroutineContext().ensureActive()
                    visit(childNode, PropertyInfo(false, childNode.size))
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
            assertEquals(0, FileOperations().copy(node(root, "source"), LocalOperationNode(root, destination), TransferOptions(move = move)))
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
        assertEquals(1, FileOperations().copy(node(root, "source"), destination, TransferOptions(move = true)))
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
        assertTrue(runCatching { engine.copy(node(root, "sample"), node(root, "dest"), TransferOptions(move = true)) }.isFailure)
        assertArrayEquals(byteArrayOf(4), Files.readAllBytes(original))
        assertArrayEquals(byteArrayOf(7), Files.readAllBytes(existing))
        val denied = LocalOperationNode(root, target, { write -> if (write) throw SecurityException("denied") })
        assertTrue(runCatching { engine.copy(node(root, "sample"), denied, TransferOptions(move = true)) }.exceptionOrNull() is SecurityException)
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
                FileOperations().copy(node(root, "sample"), node(root, "dest"), TransferOptions(move = true)) { cancel() }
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
        val failure = runCatching { FileOperations().copy(node(root, "sample"), destination, TransferOptions(move = true)) }
        assertTrue(failure.exceptionOrNull() is IOException)
        assertArrayEquals(sample, Files.readAllBytes(original))
        assertFalse(Files.exists(target.resolve("sample")))
    }

    @Test
    fun insufficientSpaceDoesNotReadOrDeleteSourceAndCleansPreparedDestination() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        val file = Files.writeString(root.resolve("source.txt"), "keep")
        val out = Files.createDirectory(root.resolve("out"))
        val source = object : OperationNode by node(root, "source.txt") {
            override val size: Long get() = Long.MAX_VALUE
            override fun openRead(): java.io.InputStream = error("Must check free space before reading")
        }
        val error = runCatching { FileOperations().copy(source, node(root, "out"), TransferOptions(move = true)) }.exceptionOrNull()
        assertEquals(appText(Msg.pc_not_enough_space), error?.message)
        assertEquals("keep", Files.readString(file))
        assertEquals(0L, Files.list(out).use { it.count() })
    }

    @Test
    fun unplugOrRevocationDuringWritePreservesSourceAndReportsFailedCleanup() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        val file = Files.writeString(root.resolve("source.txt"), "keep")
        for ((move, failure) in listOf(
            false to VolumeUnavailableException(), true to VolumeUnavailableException(), true to SecurityException("revoked")
        )) {
            val out = Files.createTempDirectory(root, "out")
            var available = true
            val local = LocalOperationNode(root, out, access = { if (!available) throw failure })
            val destination = object : OperationNode by local {
                override fun create(name: String, directory: Boolean): OperationNode {
                    val child = local.create(name, directory)
                    return object : OperationNode by child {
                        override fun openWrite(): OutputStream = object : OutputStream() {
                            override fun write(value: Int) {
                                available = false
                                throw failure
                            }
                        }
                    }
                }
            }
            val error = runCatching { FileOperations().copy(node(root, "source.txt"), destination, TransferOptions(move = move)) }.exceptionOrNull()
            assertTrue(error is IOException)
            assertTrue(error?.message.orEmpty().startsWith(appText(Msg.pc_could_not_fully_remove_the_incomplete)))
            assertEquals("keep", Files.readString(file))
            available = true
            assertEquals(0L, Files.size(out.resolve("source.txt")))
        }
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
        val keepBoth: suspend (TransferConflict) -> ConflictChoice = {
            assertTrue(it.sameObject)
            assertFalse(it.canReplace)
            assertEquals(it.source, it.existing)
            ConflictChoice.KEEP_BOTH
        }
        engine.copy(node(root, "game.zip"), directory, TransferOptions(sameParent = true), onConflict = keepBoth)
        assertArrayEquals(byteArrayOf(1), Files.readAllBytes(root.resolve("game (2).zip")))
        assertArrayEquals(byteArrayOf(2), Files.readAllBytes(reserved))
        engine.copy(node(root, "game (1).zip"), directory, TransferOptions(sameParent = true), onConflict = keepBoth)
        assertArrayEquals(byteArrayOf(2), Files.readAllBytes(root.resolve("game (3).zip")))
        val folder = Files.createDirectory(root.resolve("Games.v2"))
        Files.write(folder.resolve("save.bin"), byteArrayOf(5))
        engine.copy(node(root, "Games.v2"), directory, TransferOptions(sameParent = true), onConflict = keepBoth)
        engine.copy(node(root, "Games.v2 (1)"), directory, TransferOptions(sameParent = true), onConflict = keepBoth)
        assertArrayEquals(byteArrayOf(5), Files.readAllBytes(root.resolve("Games.v2 (2)/save.bin")))
        assertTrue(runCatching {
            engine.copy(node(root, "game.zip"), directory, TransferOptions(move = true, sameParent = true),
                onConflict = { throw AssertionError("Move must fail before asking for a decision") })
        }.exceptionOrNull() is IOException)
        assertTrue(Files.exists(source))
        assertFalse(Files.exists(root.resolve("game (4).zip")))
        assertFalse(Files.exists(root.resolve("game (1) (1).zip")))
    }

    @Test
    fun copyingIntoOwnDirectoryWaitsAndNeverReplacesTheSource() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        val original = Files.writeString(root.resolve("game.zip"), "original")
        val directory = LocalOperationNode(root, root)
        val engine = FileOperations()
        var completions = 0
        suspend fun copy(choice: ConflictChoice) = engine.copy(
            node(root, "game.zip"), directory, TransferOptions(sameParent = true),
            onConflict = {
                assertEquals(listOf("game.zip"), directory.children().map { it.name })
                choice
            },
            onCompleted = { completions++ }
        )
        copy(ConflictChoice.SKIP)
        assertTrue(runCatching { copy(ConflictChoice.CANCEL) }.exceptionOrNull() is
            kotlinx.coroutines.CancellationException)
        assertTrue(runCatching { copy(ConflictChoice.REPLACE) }.exceptionOrNull() is IOException)
        assertEquals(0, completions)
        assertEquals("original", Files.readString(original))
        assertEquals(listOf("game.zip"), directory.children().map { it.name })
    }

    @Test
    fun conflictChoicesSkipKeepBothReplaceAndCancel() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        val source = Files.writeString(root.resolve("game.zip"), "new")
        val target = Files.createDirectory(root.resolve("dest"))
        val existing = Files.writeString(target.resolve("game.zip"), "old")
        val engine = FileOperations()
        var completed = 0
        suspend fun transfer(choice: ConflictChoice, move: Boolean = false) {
            engine.copy(node(root, "game.zip"), node(root, "dest"), TransferOptions(move = move),
                onCompleted = { completed++ }, onConflict = {
                    assertEquals(3L, it.source.size)
                    assertEquals("game.zip", it.existing.name)
                    assertTrue(it.canReplace)
                    choice
                })
        }
        transfer(ConflictChoice.SKIP, move = true)
        assertEquals(0, completed)
        assertEquals("old", Files.readString(existing))
        assertTrue(Files.exists(source))
        transfer(ConflictChoice.KEEP_BOTH)
        assertEquals("new", Files.readString(target.resolve("game (1).zip")))
        assertEquals("old", Files.readString(existing))
        assertTrue(runCatching { transfer(ConflictChoice.CANCEL, move = true) }.exceptionOrNull() is
            kotlinx.coroutines.CancellationException)
        assertTrue(Files.exists(source))
        assertEquals(1, completed)
        assertEquals("old", Files.readString(existing))
        transfer(ConflictChoice.REPLACE, move = true)
        assertEquals(2, completed)
        assertEquals("new", Files.readString(existing))
        assertFalse(Files.exists(source))
        assertEquals(2, node(root, "dest").children().size)
    }

    @Test
    fun replacementFailureRemovesTemporaryFileAndPreservesBothObjects() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        val source = Files.writeString(root.resolve("game.zip"), "new")
        val target = Files.createDirectory(root.resolve("dest"))
        val existing = Files.writeString(target.resolve("game.zip"), "old")
        val engine = FileOperations()
        val result = runCatching {
            engine.copy(node(root, "game.zip"), node(root, "dest"), TransferOptions(move = true),
                onConflict = { ConflictChoice.REPLACE }) {
                assertEquals("old", Files.readString(existing))
                throw IOException("Ошибка после частичной записи")
            }
        }
        assertTrue(result.exceptionOrNull() is IOException)
        assertEquals("new", Files.readString(source))
        assertEquals("old", Files.readString(existing))
        assertEquals(listOf("game.zip"), node(root, "dest").children().map { it.name })

        assertTrue(runCatching {
            engine.copy(node(root, "game.zip"), node(root, "dest"), TransferOptions(move = true),
                onConflict = {
                    Files.writeString(existing, "edited while waiting")
                    ConflictChoice.REPLACE
                })
        }.exceptionOrNull() is IOException)
        assertEquals("new", Files.readString(source))
        assertEquals("edited while waiting", Files.readString(existing))
        assertEquals(listOf("game.zip"), node(root, "dest").children().map { it.name })
    }

    @Test
    fun directoryConflictCannotReplaceAndCanKeepBoth() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        Files.writeString(Files.createDirectory(root.resolve("Games")).resolve("new"), "new")
        val target = Files.createDirectory(root.resolve("dest"))
        val old = Files.writeString(Files.createDirectory(target.resolve("Games")).resolve("old"), "old")
        val engine = FileOperations()
        assertTrue(runCatching {
            engine.copy(node(root, "Games"), node(root, "dest"), TransferOptions(move = true), onConflict = {
                assertFalse(it.canReplace)
                assertTrue(it.canMerge)
                ConflictChoice.REPLACE
            })
        }.isFailure)
        engine.copy(node(root, "Games"), node(root, "dest"), TransferOptions(move = true), onConflict = { ConflictChoice.KEEP_BOTH })
        assertEquals("old", Files.readString(old))
        assertFalse(Files.exists(target.resolve("Games/new")))
        assertEquals("new", Files.readString(target.resolve("Games (1)/new")))
        assertFalse(Files.exists(root.resolve("Games")))
    }

    @Test
    fun mergeCopiesUniqueSubtreesAndUsesExistingChoicesForNestedFiles() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        val source = Files.createDirectories(root.resolve("Games/Saves"))
        Files.writeString(source.resolve("slot.sav"), "new slot")
        Files.writeString(Files.createDirectories(source.parent.resolve("Manual")).resolve("info"), "manual")
        val target = Files.createDirectories(root.resolve("dest/Games/Saves"))
        Files.writeString(target.resolve("slot.sav"), "old slot")
        Files.writeString(target.resolve("slot (1).sav"), "reserved slot")
        Files.writeString(target.resolve("old.sav"), "old only")
        val conflicts = mutableListOf<TransferConflict>()

        FileOperations().copy(node(root, "Games"), node(root, "dest"), onConflict = {
            conflicts.add(it)
            if (it.canMerge) ConflictChoice.MERGE else ConflictChoice.KEEP_BOTH
        })

        assertEquals(listOf("Games", "slot.sav"), conflicts.map { it.source.name })
        assertEquals(listOf("Games", "Saves"), conflicts.last().sourceFolders)
        assertEquals(listOf("Games", "Saves"), conflicts.last().destinationFolders)
        assertEquals("manual", Files.readString(target.parent.resolve("Manual/info")))
        assertEquals("old slot", Files.readString(target.resolve("slot.sav")))
        assertEquals("reserved slot", Files.readString(target.resolve("slot (1).sav")))
        assertEquals("new slot", Files.readString(target.resolve("slot (2).sav")))
        assertEquals("old only", Files.readString(target.resolve("old.sav")))
        assertEquals("new slot", Files.readString(source.resolve("slot.sav")))
    }

    @Test
    fun mergedMoveLeavesSkippedSourcesAndRemovesOnlyEmptiedFolders() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        val source = Files.createDirectories(root.resolve("Games/Saves"))
        Files.writeString(source.resolve("skip"), "original")
        Files.writeString(source.resolve("unique"), "move")
        Files.writeString(Files.createDirectories(source.parent.resolve("EmptyAfterMove")).resolve("only"), "move too")
        val target = Files.createDirectories(root.resolve("dest/Games/Saves"))
        Files.writeString(target.resolve("skip"), "keep destination")
        Files.createDirectory(target.parent.resolve("EmptyAfterMove"))
        var completed = false
        val engine = FileOperations()
        engine.copy(node(root, "Games"), node(root, "dest"), TransferOptions(move = true),
            onConflict = { if (it.canMerge) ConflictChoice.MERGE else ConflictChoice.SKIP },
            onCompleted = { completed = true })
        assertFalse(completed)
        assertEquals("original", Files.readString(source.resolve("skip")))
        assertEquals("keep destination", Files.readString(target.resolve("skip")))
        assertEquals("move", Files.readString(target.resolve("unique")))
        assertEquals("move too", Files.readString(target.parent.resolve("EmptyAfterMove/only")))
        assertFalse(Files.exists(source.resolve("unique")))
        assertFalse(Files.exists(source.parent.resolve("EmptyAfterMove")))

        engine.copy(node(root, "Games"), node(root, "dest"), TransferOptions(move = true),
            onConflict = { if (it.canMerge) ConflictChoice.MERGE else ConflictChoice.KEEP_BOTH },
            onCompleted = { completed = true })
        assertTrue(completed)
        assertFalse(Files.exists(source.parent))
        assertEquals("original", Files.readString(target.resolve("skip (1)")))
        assertEquals("keep destination", Files.readString(target.resolve("skip")))
    }

    @Test
    fun cancelledOrFailedMergePreservesUnprocessedSourcesAndCompletedMoves() = runBlocking {
        for (cancel in listOf(true, false)) {
            val root = temporary.newFolder().toPath().toRealPath()
            val source = Files.createDirectory(root.resolve("Games"))
            Files.writeString(source.resolve("1-move"), "done")
            Files.writeString(source.resolve("2-conflict"), "keep source")
            Files.writeString(source.resolve("3-pending"), "untouched")
            val target = Files.createDirectories(root.resolve("dest/Games"))
            Files.writeString(target.resolve("2-conflict"), "keep destination")
            val orderedSource = object : OperationNode by node(root, "Games") {
                override fun children() = node(root, "Games").children().sortedBy { it.name }
            }
            val result = runCatching {
                FileOperations().copy(orderedSource, node(root, "dest"), TransferOptions(move = true), onConflict = {
                    if (it.canMerge) ConflictChoice.MERGE
                    else if (cancel) ConflictChoice.CANCEL
                    else ConflictChoice.REPLACE
                }) {
                    if (!cancel && !Files.exists(source.resolve("1-move"))) throw IOException("Ошибка записи")
                }
            }
            if (cancel) assertTrue(result.exceptionOrNull() is kotlinx.coroutines.CancellationException)
            else assertTrue(result.exceptionOrNull() is IOException)
            assertEquals("done", Files.readString(target.resolve("1-move")))
            assertFalse(Files.exists(source.resolve("1-move")))
            assertEquals("keep source", Files.readString(source.resolve("2-conflict")))
            assertEquals("keep destination", Files.readString(target.resolve("2-conflict")))
            assertEquals("untouched", Files.readString(source.resolve("3-pending")))
            assertEquals(setOf("1-move", "2-conflict"), node(root, "dest/Games").children().map { it.name }.toSet())
        }
    }

    @Test
    fun mergeIsUnavailableForTheSameDirectoryOrADescendant() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        val child = Files.createDirectories(root.resolve("Games/Nested/Games"))
        val original = Files.writeString(root.resolve("Games/keep"), "original")
        val engine = FileOperations()
        val merge: suspend (TransferConflict) -> ConflictChoice = {
            assertFalse(it.canMerge)
            ConflictChoice.MERGE
        }
        assertTrue(runCatching {
            engine.copy(node(root, "Games"), LocalOperationNode(root, root), TransferOptions(sameParent = true), onConflict = merge)
        }.exceptionOrNull() is IOException)
        assertTrue(runCatching {
            engine.copy(node(root, "Games"), node(root, "Games/Nested"), onConflict = merge)
        }.exceptionOrNull() is IOException)
        assertEquals("original", Files.readString(original))
        assertTrue(node(root, "Games/Nested/Games").children().isEmpty())
        assertTrue(Files.exists(child))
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
