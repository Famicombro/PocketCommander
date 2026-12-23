package com.famicombro.pocketcommander.filesystem

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.nio.file.Files
import java.nio.file.FileAlreadyExistsException

class PublicationTest {
    @get:Rule val folder = TemporaryFolder()
    private val root by lazy { folder.root.toPath().toRealPath() }
    private val dest by lazy { Files.createDirectory(root.resolve("dest")) }
    private val parent by lazy { LocalOperationNode(root, dest) }
    private val source by lazy { LocalOperationNode(root, Files.write(root.resolve("value"), bytes)) }
    private val bytes = ByteArray(150000) { it.toByte() }
    private val final get() = dest.resolve("value")
    private class Crash : Error()
    private var crash = ""
    private val pending = mutableMapOf<String, PendingFile>()
    private val batches = mutableListOf<Int>()
    private val log = object : PublicationLog {
        override fun intend(files: List<PendingFile>) {
            files.forEach { pending[it.id] = it.copy() }
            if (crash == "intent" && files.size == 1) throw Crash()
        }
        override fun identify(files: List<PendingFile>) {
            if (crash == "beforeIdentity" && files.size == 1) throw Crash()
            batches.add(files.size)
            files.forEach {
                assertTrue(pending.containsKey(it.id))
                assertTrue(it.identity.isNotEmpty())
                pending[it.id] = it.copy()
            }
            if (crash == "identity" && files.size == 1) throw Crash()
        }
        override fun forget(files: List<PendingFile>) { files.forEach { pending.remove(it.id) } }
    }
    private fun engine() = FileOperations(PublicationSession(log))
    private fun copy(move: Boolean = false, callback: (Int) -> Unit = {}) {
        runBlocking { engine().copy(source, parent, TransferOptions(move = move), onBytes = callback) }
    }

    @Test fun hiddenUntilCommit() {
        copy {
            assertFalse(Files.exists(final))
            val row = pending.values.single()
            assertTrue(row.temporary && row.identity.isNotEmpty() && row.file.exists())
        }
        assertArrayEquals(bytes, Files.readAllBytes(final))
        assertTrue(pending.isEmpty())
    }

    @Test fun streamingMove() {
        copy(true) { assertTrue(Files.exists(source.path)); assertFalse(Files.exists(final)) }
        assertFalse(Files.exists(source.path))
        assertArrayEquals(bytes, Files.readAllBytes(final))
    }

    @Test fun treeBatchesAndPublishes() {
        val group = Files.createDirectory(root.resolve("tree"))
        repeat(1000) { Files.write(group.resolve("n$it"), byteArrayOf(it.toByte())) }
        runBlocking { engine().copy(LocalOperationNode(root, group), parent) }
        assertEquals(1000, dest.resolve("tree").toFile().list()!!.size)
        repeat(1000) { assertArrayEquals(byteArrayOf(it.toByte()), Files.readAllBytes(dest.resolve("tree/n$it"))) }
        assertEquals(16, batches.drop(1).size)
        assertTrue(batches.all { it <= 64 })
        assertTrue(pending.isEmpty())
    }

    @Test fun compatibilitySyncErrorRollsBackBeforeSourceRemoval() {
        val target = object : OperationNode by parent {
            override fun syncMoveDirectory() { throw IOException("fsync") }
        }
        val session = PublicationSession(log, { true })
        assertThrows(IOException::class.java) {
            runBlocking { FileOperations(session).copy(source, target, TransferOptions(move = true)) }
        }
        assertTrue(Files.exists(source.path))
        assertFalse(Files.exists(final))
    }

    @Test fun existingDestinationOnlyReplacedByExplicitChoice() {
        Files.write(final, byteArrayOf(91))
        runBlocking { engine().copy(source, parent, onConflict = { ConflictChoice.REPLACE }) }
        assertArrayEquals(bytes, Files.readAllBytes(final))
        assertTrue(pending.isEmpty())
    }

    @Test fun lateConflictDoesNotOverwrite() {
        val other = byteArrayOf(91)
        assertThrows(FileAlreadyExistsException::class.java) {
            copy(true) { if (Files.notExists(final)) Files.write(final, other) }
        }
        assertArrayEquals(other, Files.readAllBytes(final))
        assertArrayEquals(bytes, Files.readAllBytes(source.path))
        assertEquals(1, dest.toFile().list()!!.size)
    }

    @Test fun publicationFailureKeepsOriginal() {
        val session = PublicationSession(log, publish = { p, n, name ->
            if (name == "value") throw IOException("rename")
            (n as LocalOperationNode).publishAs(p as LocalOperationNode, name)
        })
        assertThrows(IOException::class.java) {
            runBlocking { FileOperations(session).copy(source, parent, TransferOptions(move = true)) }
        }
        assertTrue(Files.exists(source.path))
        assertEquals(0, dest.toFile().list()!!.size)
    }

    @Test fun writeFailureCancellationAndNoSpace() {
        for (error in listOf(IOException("EIO"), IOException("ENOSPC"), CancellationException("stop"))) {
            assertThrows(error.javaClass) { copy(true) { throw error } }
            assertTrue(Files.exists(source.path))
            assertEquals(0, dest.toFile().list()!!.size)
        }
    }

    @Test fun shortReadAndReplacementStaySafe() {
        val incomplete = object : OperationNode by source {
            override fun openRead() = bytes.inputStream(0, 60)
        }
        for (replace in listOf(false, true)) {
            if (replace) Files.write(final, byteArrayOf(8))
            assertThrows(IOException::class.java) {
                runBlocking { engine().copy(incomplete, parent, TransferOptions(move = true),
                    onConflict = { ConflictChoice.REPLACE }) }
            }
            if (replace) assertArrayEquals(byteArrayOf(8), Files.readAllBytes(final))
            else assertFalse(Files.exists(final))
            assertTrue(Files.exists(source.path))
        }
    }

    @Test fun compatibilityRequiresOneConsentAndNeverRemovesSource() {
        var asks = 0
        val session = PublicationSession(log, { assertTrue(it); asks++; true }, { _, _, _ -> throw PublicationUnavailable() })
        val engine = FileOperations(session)
        repeat(2) { i ->
            assertThrows(IOException::class.java) {
                runBlocking { engine.copy(source, parent, TransferOptions(move = true, targetName = "n$i")) }
            }
            assertTrue(Files.exists(source.path))
            assertArrayEquals(bytes, Files.readAllBytes(dest.resolve("n$i")))
        }
        assertEquals(1, asks)
    }

    @Test fun automaticCopyStillJournalsAndDoesNotAuthorizeMove() {
        var asks = 0
        var probes = 0
        val engine = FileOperations(PublicationSession(log, { move ->
            assertTrue(move)
            asks++
            false
        }, { _, _, _ -> probes++; throw PublicationUnavailable() }))
        runBlocking {
            engine.copy(source, parent) {
                val row = pending.values.single()
                assertFalse(row.temporary)
                assertTrue(row.identity.isNotEmpty())
            }
        }
        assertEquals(0, asks)
        assertTrue(pending.isEmpty())
        assertArrayEquals(bytes, Files.readAllBytes(final))
        assertThrows(FileAlreadyExistsException::class.java) { runBlocking { engine.copy(source, parent) } }
        assertThrows(CancellationException::class.java) {
            runBlocking { engine.copy(source, parent, TransferOptions(move = true, targetName = "another")) }
        }
        assertEquals(1, asks)
        assertEquals(1, probes)
        assertTrue(Files.exists(source.path))
        assertFalse(Files.exists(dest.resolve("another")))
    }

    @Test fun refusedCompatibilityWritesNothing() {
        val session = PublicationSession(log, { false }, { _, _, _ -> throw PublicationUnavailable() })
        assertThrows(CancellationException::class.java) {
            runBlocking { FileOperations(session).copy(source, parent, TransferOptions(move = true)) }
        }
        assertTrue(Files.exists(source.path))
        assertEquals(0, dest.toFile().list()!!.size)
    }

    @Test fun crashBeforeObject() = interrupted("intent")
    @Test fun crashBeforeIdentity() = interrupted("beforeIdentity")
    @Test fun crashBeforeWrite() = interrupted("identity")
    @Test fun crashDuringWrite() = interrupted("write")

    private fun interrupted(phase: String) {
        crash = phase
        assertThrows(Crash::class.java) { copy(true) { throw Crash() } }
        assertTrue(Files.exists(source.path))
        assertFalse(Files.exists(final))
        val row = pending.values.single()
        assertEquals(phase != "intent", row.file.exists())
        assertEquals(phase == "write" || phase == "identity", row.identity.isNotEmpty())
        if (phase != "write") assertEquals(0L, row.file.length())
    }

    @Test fun crashAfterPublicationNeverTargetsFinalName() {
        val session = PublicationSession(log, publish = { p, n, name ->
            val result = (n as LocalOperationNode).publishAs(p as LocalOperationNode, name)
            if (name == "value") throw Crash()
            result
        })
        assertThrows(Crash::class.java) {
            runBlocking { FileOperations(session).copy(source, parent, TransferOptions(move = true)) }
        }
        assertTrue(Files.exists(source.path))
        assertArrayEquals(bytes, Files.readAllBytes(final))
        assertFalse(pending.values.single().file.exists())
    }

    @Test fun recoveryRequiresIndependentEvidence() {
        val row = PendingFile("folder", ".pc-x.tmp", true, "x", "dev:ino", "secret")
        assertTrue(row.matches("dev:ino", "secret", false))
        assertFalse(row.matches("dev:ino", "secret", true))
        assertFalse(row.matches("dev:ino", "", false))
        assertFalse(row.matches("new", "secret", false))
        assertFalse(row.copy(name = ".pc-y.tmp").matches("dev:ino", "secret", false))
        assertFalse(row.copy(temporary = false).matches("dev:ino", "secret", false))
    }

    @Test fun cleanupAfterRestartChecksOwnershipAgainAndLeavesSimilarNamesAlone() {
        val records = listOf("ours", "active", "replaced", "unknown").map { id ->
            PendingFile(root.toString(), ".pc-$id.tmp", true, id, "key", "secret").also { it.file.writeText(id) }
        }
        val unrelated = Files.writeString(root.resolve(".pc-similar.tmp"), "user")
        val removed = cleanupConfirmed(records, { row ->
            row.matches(if (row.id == "replaced") "different" else "key",
                if (row.id == "unknown") "" else "secret", row.id == "active")
        }, { Files.delete(it.file.toPath()) })
        assertEquals(listOf(records.first()), removed)
        assertFalse(records.first().file.exists())
        records.drop(1).forEach { assertEquals(it.id, it.file.readText()) }
        assertEquals("user", Files.readString(unrelated))
    }

    @Test fun hardLinkOrderAndSyncFailure() {
        val steps = mutableListOf<String>()
        finishLink({ steps += "sync" }, { steps += "check" }, { steps += "unlink" })
        assertEquals(listOf("check", "sync", "check", "unlink", "sync"), steps)
        assertThrows(IOException::class.java) {
            finishLink({ throw IOException("sync") }, {}, { fail() })
        }
    }
}
