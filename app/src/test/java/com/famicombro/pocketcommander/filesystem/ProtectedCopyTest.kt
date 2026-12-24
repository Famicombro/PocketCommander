package com.famicombro.pocketcommander.filesystem

import com.famicombro.pocketcommander.R.string as Msg
import com.famicombro.pocketcommander.appText

import java.io.*
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProtectedCopyTest {
    @get:Rule val temp = TemporaryFolder()
    private val parts = listOf("data", "example.game", "files")
    private val mode = ReadMode.ADB
    private val parent = WriteStamp(1, 1, 10001, 10001, 0x41f8, "test", 0, 0)
    private val original = parent.copy(ino = 2, mode = 0x81b0, size = 3)
    private val data = mutableMapOf("slot" to "old".toByteArray())
    private val stamps = mutableMapOf("slot" to original)
    private var next = 3L
    private var fault = ""
    private val barriers = mutableListOf<WriteOp>()
    private val reader = object : AdbReader {
        override fun checkSession() = Unit
        override fun list(parts: List<String>, device: Long, inode: Long): InputStream = packet {
            val item = stamps.getValue("child")
            writeBoolean(true)
            writeUTF("child")
            writeBoolean(false)
            writeLong(item.size)
            writeLong(0)
            writeLong(item.dev)
            writeLong(item.ino)
            writeBoolean(false)
        }.inputStream()
        override fun read(parts: List<String>, device: Long, inode: Long): InputStream =
            data.getValue(parts.last()).inputStream()
    }

    private val port = WritePort { request ->
        val q = WriteRequest.decode(request.encode())
        val key = q.name
        when (q.op) {
            WriteOp.PUBLISH -> {
                require(q.expected == stamps[key])
                if (q.temporary in data) throw FileAlreadyExistsException(q.temporary)
                if (q.temporary == "moving") barriers.add(q.op)
                data[q.temporary] = data.remove(key)!!
                stamps.remove(key)!!.also { stamps[q.temporary] = it }
            }
            WriteOp.REMOVE -> error("Unexpected removal")
            WriteOp.PROBE -> if (fault == "denied") throw IOException("EACCES") else parent
            WriteOp.RELEASE -> parent
            WriteOp.FILE -> {
                if (key in data) throw FileAlreadyExistsException(key)
                data[key] = byteArrayOf()
                val base = if (fault == "natural") original.copy(uid = 2000, gid = 9997,
                    mode = 0x81a4, label = "file") else original
                base.copy(ino = next++, size = 0, uid = if (fault == "owner") 10002 else base.uid,
                    gid = if (fault == "group") 1078 else base.gid).also {
                    require(it.emulatedChildMismatch(requireNotNull(q.parent), false) == null)
                    stamps[key] = it
                }
            }
            WriteOp.APPEND -> {
                if (fault == "space") throw IOException("ENOSPC")
                if (fault == "lost") writePermits.disable(mode)
                data[key] = data.getValue(key) + q.payload
                stamps.getValue(key).copy(size = data.getValue(key).size.toLong()).also { stamps[key] = it }
            }
            WriteOp.SYNC_DIRECTORY -> {
                require(q.parent == parent)
                barriers.add(q.op)
                if (fault == "dirSync") throw IOException("EIO")
                parent
            }
            WriteOp.SEAL -> {
                barriers.add(q.op)
                if (fault == "fileSync") throw IOException("EIO")
                if (fault == "corrupt") data.getValue(key)[0] = 0
                stamps.getValue(key)
            }
            WriteOp.INSPECT -> stamps.getValue(key)
            WriteOp.VERIFY -> stamps.getValue(q.temporary)
            WriteOp.SWAP -> {
                require(stamps[key] == q.expected && q.payload.size == 64)
                data[key] = data.remove(q.temporary)!!
                stamps[key] = stamps.remove(q.temporary)!!
                if (fault == "ack") {
                    fault = ""
                    throw IOException()
                }
                stamps.getValue(key)
            }
            WriteOp.CLEANUP -> {
                data.remove(key)
                stamps.remove(key) ?: parent
            }
            WriteOp.DIRECTORY -> parent.copy(ino = next++, uid = 2000, gid = 2000, label = "folder").also {
                require(it.emulatedChildMismatch(requireNotNull(q.parent), true) == null)
                stamps[key] = it
            }
        }
    }

    private fun copy(name: String = "slot", move: Boolean = false) = runBlocking {
        val root = temp.root.toPath().toRealPath()
        val path = Files.write(root.resolve(name), "new".toByteArray())
        val target = ProtectedTarget.connect(AdbNode.directory(parts, reader), temp.root, transport = port)
        FileOperations().copy(LocalOperationNode(root, path, volumeId = "primary"), target, TransferOptions(move = move),
            onConflict = { require(it.canReplace); ConflictChoice.REPLACE }) {
            if (fault == "cancel") throw CancellationException()
        }
    }

    @org.junit.After fun reset() = writePermits.disable(mode)

    @Test fun noImplicitGrantOrReuse() {
        assertThrows(SecurityException::class.java) { copy() }
        val permits = WritePermits()
        permits.enable(mode)
        val token = permits.state.value[mode]
        assertThrows(SecurityException::class.java) { permits.require(ReadMode.SU, token) }
        permits.disable(mode)
        permits.enable(mode)
        assertThrows(SecurityException::class.java) { permits.require(mode, token) }
    }

    @Test fun writeEligibilityTracksSessionAndScope() {
        val permits = WritePermits()
        for (m in ReadMode.entries) {
            val path = if (m == mode) parts else listOf("storage", "emulated", "0", "Android") + parts
            assertFalse(permits.canWriteIn(m, path))
            permits.enable(m)
            assertTrue(permits.canWriteIn(m, path))
            assertFalse(permits.canWriteIn(m, path.dropLast(1)))
            permits.disable(m)
            assertFalse(permits.canWriteIn(m, path))
        }
    }

    @Test fun liveProbeDenialReachesCallerBeforeMutation() {
        writePermits.enable(mode)
        fault = "denied"
        assertTrue(writePermits.canWriteIn(mode, parts))
        assertEquals("EACCES", assertThrows(IOException::class.java) { copy() }.message)
        assertEquals("old", String(data.getValue("slot")))
        assertEquals(original, stamps.getValue("slot"))
        assertEquals("new", File(temp.root, "slot").readText())
    }

    @Test fun onlyAppFilesOnPrimary() {
        for (m in ReadMode.entries) {
            val prefix = if (m == mode) emptyList() else listOf("storage", "emulated", "0", "Android")
            checkWriteDirectory(m, prefix + parts)
            for (p in listOf("system", "vendor", "boot", "proc", "dev", "sys", "data/data", "data/user/0"))
                assertTrue(runCatching { checkWriteDirectory(m, p.split('/')) }.isFailure)
            for (name in listOf("..", "a/b", "a\\b", ".", "x\u0000"))
                assertTrue(runCatching { checkWriteDirectory(m, prefix + parts + name) }.isFailure)
        }
    }

    @Test fun createAndReplaceWithVerifiedBackup() {
        writePermits.enable(mode)
        assertEquals(1, copy("another")) // skipped timestamp still completes the verified copy
        copy()
        assertEquals("new", String(data.getValue("another")))
        assertEquals("new", String(data.getValue("slot")))
        assertTrue(original.sameAttributes(stamps.getValue("slot")))
        assertEquals("old", temp.root.walk().single { it.name == "original" }.readText())
    }

    @Test fun moveCompatibleProtectedReplacementSyncsAndKeepsOriginal() {
        writePermits.enable(mode)
        val root = temp.root.toPath().toRealPath()
        val path = Files.write(root.resolve("slot"), "new".toByteArray())
        val target = ProtectedTarget.connect(AdbNode.directory(parts, reader), temp.root, transport = port)
        val log = object : PublicationLog {
            override fun intend(files: List<PendingFile>) {}
            override fun identify(files: List<PendingFile>) {}
            override fun forget(files: List<PendingFile>) {}
        }
        val engine = FileOperations(PublicationSession(log, { true }, { _, _, _ -> throw PublicationUnavailable() }))
        val error = assertThrows(IOException::class.java) {
            runBlocking {
                engine.copy(LocalOperationNode(root, path, volumeId = "primary"), target, TransferOptions(move = true),
                    onConflict = { ConflictChoice.REPLACE }, onCompleted = { fail("Unexpected completed move") })
            }
        }
        assertEquals(appText(Msg.pc_compatibility_copy_saved), error.message)
        assertEquals("new", Files.readString(path))
        assertEquals("new", String(data.getValue("slot")))
        assertEquals(listOf(WriteOp.SEAL, WriteOp.SYNC_DIRECTORY), barriers)
    }

    @Test fun movePublishesBetweenSealAndDirectorySync() = runBlocking {
        writePermits.enable(mode)
        val root = temp.root.toPath().toRealPath()
        val path = Files.write(root.resolve("moving"), "new".toByteArray())
        val target = ProtectedTarget.connect(AdbNode.directory(parts, reader), temp.root, transport = port)
        val log = object : PublicationLog {
            override fun intend(files: List<PendingFile>) {}
            override fun identify(files: List<PendingFile>) {}
            override fun forget(files: List<PendingFile>) {}
        }
        FileOperations(PublicationSession(log)).copy(LocalOperationNode(root, path, volumeId = "primary"),
            target, TransferOptions(move = true))
        assertEquals(listOf(WriteOp.SEAL, WriteOp.PUBLISH, WriteOp.SYNC_DIRECTORY), barriers)
        assertFalse(Files.exists(path))
        assertEquals("new", String(data.getValue("moving")))
    }

    @Test fun moveSyncErrorsPreserveSource() {
        writePermits.enable(mode)
        for (error in listOf("fileSync", "dirSync")) {
            fault = error
            barriers.clear()
            assertThrows(IOException::class.java) { copy("moving", move = true) }
            assertEquals("new", File(temp.root, "moving").readText())
            assertFalse("moving" in data)
            assertEquals(if (error == "fileSync") listOf(WriteOp.SEAL)
                else listOf(WriteOp.SEAL, WriteOp.SYNC_DIRECTORY), barriers)
        }
    }

    @Test fun moveOnlyRemovesSourceAfterVerification() {
        writePermits.enable(mode)
        fault = "corrupt"
        assertTrue(runCatching { copy(move = true) }.isFailure)
        assertEquals("new", File(temp.root, "slot").readText())
        fault = ""
        barriers.clear()
        copy("moved", move = true)
        assertEquals(listOf(WriteOp.SEAL, WriteOp.SYNC_DIRECTORY), barriers)
        assertFalse(File(temp.root, "moved").exists())
        assertEquals("new", String(data.getValue("moved")))
        assertEquals("old", String(data.getValue("slot")))
    }

    @Test fun folderCopyAcrossAllModes() = runBlocking {
        fault = "natural"
        val root = temp.root.toPath().toRealPath()
        val folder = Files.createDirectory(root.resolve("folder"))
        val bytes = ByteArray(WRITE_CHUNK + 23) { it.toByte() }
        Files.write(folder.resolve("child"), bytes)
        for (m in ReadMode.entries) {
            val prefix = if (m == mode) emptyList() else listOf("storage", "emulated", "0", "Android")
            writePermits.enable(m)
            try {
                val target = ProtectedTarget.connect(AdbNode.directory(prefix + parts, reader, m), temp.root, transport = port)
                FileOperations().copy(LocalOperationNode(root, folder, volumeId = "primary"), target)
                assertArrayEquals(bytes, data.remove("child"))
            } finally { writePermits.disable(m) }
        }
    }

    @Test fun emulatedCreationAcceptsNaturalAttributesButChecksVolumeAndType() {
        for (uid in listOf(2000, 0, 10002)) {
            val folder = parent.copy(uid = uid, gid = 2000, mode = 0x41ed, label = "folder")
            val file = original.copy(uid = uid, gid = 9997, mode = 0x81a4, label = "file")
            assertNull(folder.emulatedChildMismatch(parent, true))
            assertNull(file.emulatedChildMismatch(parent, false))
            assertNull(file.emulatedChildMismatch(folder, false))
            assertNotNull(file.emulatedChildMismatch(parent, true))
            assertNotNull(folder.emulatedChildMismatch(parent, false))
            assertNotNull(file.copy(dev = 2).emulatedChildMismatch(parent, false))
            assertNotNull(file.copy(mode = 0xa1ff).emulatedChildMismatch(parent, false))
            assertFalse(file.sameNode(file.copy(ino = file.ino + 1)))
            assertFalse(file.sameNode(file.copy(uid = 10001)))
        }
    }

    @Test fun replacementRequiresOriginalAttributesEvenForNaturalCreation() {
        for (stage in listOf(original.copy(uid = 2000), original.copy(gid = 9997),
            original.copy(mode = 0x81a4), original.copy(label = "different"))) {
            assertNull(stage.emulatedChildMismatch(parent, false))
            assertNotNull(original.replacementMismatch(stage))
        }
    }

    @Test fun naturalGroupForCreationDoesNotAuthorizeChangingOriginalGroup() {
        writePermits.enable(mode)
        fault = "group"
        assertTrue(assertThrows(IOException::class.java) { copy() }.message.orEmpty().contains(appText(Msg.pc_group_gid)))
        assertEquals(original, stamps.getValue("slot"))
        assertEquals("old", String(data.getValue("slot")))
        assertEquals("new", File(temp.root, "slot").readText())
    }

    @Test fun viewerSnapshotIsSeekableAndRejectsTruncation() {
        val source = AdbNode.directory(parts, reader).child("slot", false, original)
        RandomAccessFile(temp.newFile(), "rw").use {
            fillVerifiedSnapshot(it, source)
            it.seek(1)
            assertEquals('l'.code, it.read())
            it.seek(0)
            assertEquals('o'.code, it.read())
        }
        data["slot"] = byteArrayOf(1)
        RandomAccessFile(temp.newFile(), "rw").use { file ->
            assertThrows(IOException::class.java) { fillVerifiedSnapshot(file, source) }
        }
    }

    @Test fun removeNeedsLivePermitAndMatchingIdentity() = runBlocking {
        var removed = false
        var current = original
        val service = object : AdbReader by reader {
            override fun writeCommand(request: ByteArray): ByteArray {
                val q = WriteRequest.decode(request)
                if (q.op == WriteOp.REMOVE) {
                    require(q.expected == current)
                    removed = true
                }
                return packet { writeByte(0); (if (q.op == WriteOp.PROBE) parent else current).put(this) }
            }
        }
        val node = AdbNode.directory(parts, service).child("slot", false, original)
        writePermits.enable(mode)
        val token = writePermits.state.value[mode]
        val authorized = node.forRemoval(token)
        authorized.checkDeletion()
        writePermits.disable(mode)
        assertThrows(SecurityException::class.java) { authorized.deleteEmpty() }
        writePermits.enable(mode)
        val fresh = node.forRemoval(writePermits.state.value[mode])
        current = original.copy(ino = 99)
        assertTrue(runCatching { FileOperations().delete(fresh) }.isFailure)
        assertFalse(removed)
        current = original
        FileOperations().delete(fresh)
        assertTrue(removed)
    }

    @Test fun failuresKeepOriginal() {
        for (reason in listOf("cancel", "space", "corrupt", "owner", "ack", "lost")) {
            writePermits.enable(mode)
            fault = reason
            assertTrue(reason, runCatching { copy() }.isFailure)
            assertEquals(reason, "old", String(data.getValue("slot")))
            assertTrue(original.sameAttributes(stamps.getValue("slot")))
            assertEquals("new", File(temp.root, "slot").readText())
        }
    }
}
