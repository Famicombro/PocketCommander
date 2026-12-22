package com.famicombro.pocketcommander.filesystem

import com.famicombro.pocketcommander.R.string as Msg
import com.famicombro.pocketcommander.appText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files

class MoveSyncTest {
    @get:Rule val folder = TemporaryFolder()

    private enum class Fault { NONE, FILE, DIRECTORY, UNSUPPORTED, CANCEL }

    @Test fun singleFileSyncsBeforeVerificationAndRemoval() = exercise()
    @Test fun treeSyncsEveryFileAndDirectoryOnce() = exercise(tree = true)
    @Test fun replacementSyncsParentAfterCommit() = exercise(replace = true)
    @Test fun failedSyncRollsBackNewFile() = exercise(Fault.FILE)
    @Test fun failedSyncKeepsPreviousDestination() = exercise(Fault.FILE, replace = true)
    @Test fun failedDirectorySyncRollsBackTree() = exercise(Fault.DIRECTORY, tree = true)
    @Test fun failedDirectorySyncAfterCommitKeepsBoth() = exercise(Fault.DIRECTORY, replace = true)
    @Test fun unsupportedSyncKeepsVerifiedCopyAndSource() = exercise(Fault.UNSUPPORTED)
    @Test fun cancellationBeforeRemovalRollsBack() = exercise(Fault.CANCEL)
    @Test fun copyDoesNotForceWrites() = exercise(move = false)

    private fun exercise(fault: Fault = Fault.NONE, tree: Boolean = false, replace: Boolean = false, move: Boolean = true) {
        val root = folder.root.toPath().toRealPath()
        val dest = Files.createDirectory(root.resolve("dest"))
        val source = root.resolve("item")
        val target = dest.resolve("item")
        val data = ByteArray(150000) { it.toByte() }
        val old = byteArrayOf(9)
        if (replace) Files.write(target, old)
        if (tree) {
            Files.createDirectories(source.resolve("sub"))
            Files.write(source.resolve("a"), data)
            Files.write(source.resolve("sub/b"), data)
        } else Files.write(source, data)
        val events = mutableListOf<String>()
        fun track(node: OperationNode): OperationNode = object : OperationNode by node {
            override fun create(name: String, directory: Boolean): OperationNode {
                val child = node.create(name, directory)
                // Local atomic replacement requires the original LocalOperationNode.
                return if (replace && fault != Fault.FILE) child else track(child)
            }
            override fun syncMoveFile(output: OutputStream): Boolean {
                events.add("file")
                when (fault) {
                    Fault.FILE -> throw IOException("fsync")
                    Fault.UNSUPPORTED -> return false
                    Fault.CANCEL -> throw CancellationException("cancel")
                    else -> return node.syncMoveFile(output)
                }
            }
            override fun openRead() = node.openRead().also { events.add("verify") }
            override fun syncMoveDirectory() {
                events.add(node.name)
                assertTrue(Files.exists(source))
                if (replace) assertArrayEquals(data, Files.readAllBytes(target))
                if (fault == Fault.DIRECTORY && node.name == "dest") throw IOException("directory")
            }
        }
        val observer = object : OperationObserver {
            override fun fileStarted(name: String) {}
            override fun bytesProcessed(count: Long) {}
            override fun fileProcessed() {}
            override fun sourceRemovalStarted(files: Long, verificationBytes: Long?, verifiesContents: Boolean) {
                events.add("remove")
            }
        }
        var completed = false
        val error = runCatching {
            runBlocking {
                FileOperations().copy(LocalOperationNode(root, source), track(LocalOperationNode(root, dest)),
                    TransferOptions(move = move), onConflict = { ConflictChoice.REPLACE },
                    onCompleted = { completed = true }, observer = observer)
            }
        }.exceptionOrNull()
        when (fault) {
            Fault.NONE -> assertNull(error)
            Fault.CANCEL -> assertTrue(error is CancellationException)
            Fault.UNSUPPORTED -> assertEquals(appText(Msg.pc_move_sync_unsupported), error?.message)
            Fault.FILE -> assertEquals("fsync", error?.message)
            Fault.DIRECTORY -> assertEquals(if (replace) appText(Msg.pc_move_replaced_sync_failed) else "directory", error?.message)
        }
        assertEquals(fault == Fault.NONE, completed)
        assertEquals(move && completed, "remove" in events)
        assertEquals(!move || !completed, Files.exists(source))
        if (Files.exists(source)) assertArrayEquals(data, Files.readAllBytes(if (tree) source.resolve("sub/b") else source))
        when {
            replace && fault == Fault.FILE -> assertArrayEquals(old, Files.readAllBytes(target))
            !completed && !replace && fault != Fault.UNSUPPORTED -> assertFalse(Files.exists(target))
            tree -> {
                assertArrayEquals(data, Files.readAllBytes(target.resolve("a")))
                assertArrayEquals(data, Files.readAllBytes(target.resolve("sub/b")))
                assertEquals(2, events.count { it == "file" })
                assertEquals(listOf("sub", "item", "dest", "remove"), events.takeLast(4))
            }
            else -> assertArrayEquals(data, Files.readAllBytes(target))
        }
        if (replace) assertEquals(listOf("item"), dest.toFile().list()!!.toList())
        if (!move) assertTrue(events.isEmpty())
        else if (!tree && !replace && completed) assertEquals(listOf("file", "verify", "dest", "remove"), events)
        else if (fault == Fault.UNSUPPORTED) assertTrue("verify" in events)
    }
}
