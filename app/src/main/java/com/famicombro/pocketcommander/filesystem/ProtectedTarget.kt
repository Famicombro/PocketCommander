package com.famicombro.pocketcommander.filesystem

import com.famicombro.pocketcommander.R.string as Msg
import com.famicombro.pocketcommander.appText

import java.io.*
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

// A destination for FileOperations.copy only. Navigation and deletion keep using AdbNode.
internal class ProtectedTarget private constructor(
    private val node: AdbNode, private val port: WritePort, private val batch: String,
    private val backups: File, private val cache: OperationCache, private val parent: ProtectedTarget?, private var stamp: WriteStamp,
    private val created: Boolean
) : OperationNode by node {
    companion object {
        fun connect(node: AdbNode, backups: File, token: Any? = writePermits.state.value[node.mode],
                    transport: WritePort = WritePort(node::send),
                    cache: OperationCache = OperationCache(backups)): ProtectedTarget {
            checkWriteDirectory(node.mode, node.parts)
            val port = WritePort {
                writePermits.require(node.mode, token)
                transport.call(it)
            }
            val batch = UUID.randomUUID().toString()
            val stamp = port.call(WriteRequest(WriteOp.PROBE, batch, node.parts))
            return ProtectedTarget(node, port, batch, backups, cache, null, stamp, false)
        }
    }

    override val size get() = stamp.size.takeUnless { isDirectory }
    val mode get() = node.mode
    fun openSnapshot(source: OperationNode, check: () -> Unit): InputStream {
        val stage = cache.create(source.size, anonymous = true)
        val file = try {
            verifiedSnapshot(stage.directory, source, check)
        } catch (error: Throwable) {
            stage.close()
            throw error
        }
        return object : InputStream() {
            override fun read() = file.read()
            override fun read(b: ByteArray, off: Int, len: Int) = file.read(b, off, len)
            override fun close() {
                try { file.close() } finally { stage.close() }
            }
        }
    }
    private var hash: ByteArray? = null
    private var consumed = false

    fun checkLive() {
        port.call(WriteRequest(WriteOp.PROBE, batch, node.parts, stamp))
    }

    // close() calls SEAL, which fsyncs the file and propagates errors before verification.
    override fun syncMoveFile(output: OutputStream) = true

    override fun syncMoveDirectory() {
        port.call(WriteRequest(WriteOp.SYNC_DIRECTORY, batch, node.parts, stamp))
    }

    fun release() {
        runCatching { port.call(WriteRequest(WriteOp.RELEASE, batch, node.parts, stamp)) }
    }

    private fun child(name: String, op: WriteOp): ProtectedTarget {
        validateOperationName(name)
        checkWriteDirectory(node.mode, node.parts + name)
        val info = port.call(WriteRequest(op, batch, node.parts, stamp, name))
        val directory = info.mode and 0xf000 == 0x4000
        return ProtectedTarget(node.child(name, directory, info), port, batch, backups, cache, this, info, op != WriteOp.INSPECT)
    }

    override fun create(name: String, directory: Boolean) =
        child(name, if (directory) WriteOp.DIRECTORY else WriteOp.FILE)
    override fun namedChild(name: String) = child(name, WriteOp.INSPECT)

    private fun request(op: WriteOp, bytes: ByteArray = byteArrayOf(), temporary: String = ""): WriteStamp {
        val folder = requireNotNull(parent)
        return port.call(WriteRequest(op, batch, folder.node.parts, folder.stamp, name, stamp,
            temporary, stamp.size, bytes))
    }

    internal fun createStage(name: String, finalName: String): ProtectedTarget {
        checkWriteDirectory(mode, node.parts + finalName)
        val info = port.call(WriteRequest(WriteOp.FILE, batch, node.parts, stamp, name, temporary = finalName))
        return ProtectedTarget(node.child(name, false, info), port, batch, backups, cache, this, info, true)
    }

    internal fun publishAs(finalName: String): ProtectedTarget {
        val folder = requireNotNull(parent)
        validateOperationName(finalName)
        checkWriteDirectory(mode, folder.node.parts + finalName)
        val info = request(WriteOp.PUBLISH, temporary = finalName)
        consumed = true
        return ProtectedTarget(folder.node.child(finalName, false, info), port, batch, backups, cache,
            folder, info, true).also { it.hash = hash }
    }

    fun cleanup() {
        require(created)
        if (!consumed) request(WriteOp.CLEANUP)
    }

    override fun openWrite(): OutputStream {
        require(created && !isDirectory && stamp.size == 0L && hash == null)
        return object : OutputStream() {
            private val digest = MessageDigest.getInstance("SHA-256")
            private var count = 0L
            override fun write(b: Int) = write(byteArrayOf(b.toByte()))
            override fun write(b: ByteArray, off: Int, len: Int) {
                require(hash == null)
                var pos = off
                while (pos < off + len) {
                    val end = minOf(pos + WRITE_CHUNK, off + len)
                    stamp = request(WriteOp.APPEND, b.copyOfRange(pos, end))
                    digest.update(b, pos, end - pos)
                    count += end - pos
                    pos = end
                }
            }
            override fun close() {
                if (hash != null) return
                stamp = request(WriteOp.SEAL)
                if (stamp.size != count) throw IOException(appText(Msg.pc_copy_size_mismatch))
                hash = digest.digest()
            }
        }
    }

    override fun prepareReplacement(source: OperationNode): SafeReplacement? {
        if (created || isDirectory || parent == null) return null
        source.requireSeparate(this)
        return SafeReplacement { prepared ->
            val stage = prepared as ProtectedTarget
            require(stage.parent === parent && stage.created && stage.hash != null)
            stamp.replacementMismatch(stage.stamp)?.let { throw IOException(appText(Msg.pc_replacement_blocked_attribute_mismatch, it)) }
            replace(stage)
        }
    }

    private suspend fun checksum(input: InputStream, output: OutputStream? = null): ByteArray = input.use {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(WRITE_CHUNK)
        var count = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            val n = it.read(buffer)
            if (n < 0) break
            count += n
            if (count > stamp.size) throw IOException(appText(Msg.pc_file_size_changed))
            output?.write(buffer, 0, n)
            digest.update(buffer, 0, n)
        }
        if (count != stamp.size) throw IOException(appText(Msg.pc_incomplete_copy))
        digest.digest()
    }

    private suspend fun replace(stage: ProtectedTarget): OperationNode {
        val folder = requireNotNull(parent)
        val id = UUID.randomUUID().toString()
        val dir = File(backups, "restore/$id")
        if (!dir.mkdirs()) throw IOException(appText(Msg.pc_backup_storage_unavailable))
        val backup = File(dir, "original")
        val original = try {
            // Count available bytes only. Do not rely on evicting other apps' caches.
            if (dir.usableSpace < stamp.size) throw IOException()
            val sum = backup.outputStream().use { out -> checksum(openRead(), out).also { out.fd.sync() } }
            require(checksum(backup.inputStream()).contentEquals(sum))
            require(checksum(openRead()).contentEquals(sum))
            File(dir, "record").outputStream().use { out ->
                val data = DataOutputStream(out)
                data.writeUTF(node.mode.name)
                data.writeUTF(node.parts.joinToString("/"))
                stamp.put(data)
                data.write(sum)
                out.fd.sync()
            }
            sum
        } catch (e: Exception) {
            backup.delete()
            if (e is CancellationException) throw e
            throw IOException(appText(Msg.pc_could_not_create_and_verify_backup))
        }
        val fresh = requireNotNull(stage.hash)
        require(request(WriteOp.VERIFY, original + fresh, stage.name) == stage.stamp)
        currentCoroutineContext().ensureActive()
        try {
            require(request(WriteOp.SWAP, original + fresh, stage.name) == stage.stamp)
            stage.consumed = true
            val result = folder.namedChild(name)
            require(result.stamp == stage.stamp && result.checksum(result.openRead()).contentEquals(fresh))
            return result
        } catch (error: Exception) {
            val restored = kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                runCatching {
                    val current = folder.namedChild(name)
                    if (current.stamp == stamp) return@runCatching current.checksum(current.openRead()).contentEquals(original)
                    require(current.stamp == stage.stamp)
                    stage.consumed = true
                    val rollback = folder.create(".pocket-commander-${UUID.randomUUID()}.tmp", false)
                    try {
                        rollback.openWrite().use { out -> backup.inputStream().use { it.copyTo(out, WRITE_CHUNK) } }
                        require(original.contentEquals(rollback.hash))
                        current.request(WriteOp.VERIFY, fresh + original, rollback.name)
                        current.request(WriteOp.SWAP, fresh + original, rollback.name)
                    } catch (e: Exception) {
                        runCatching { rollback.cleanup() }
                        throw e
                    }
                    val result = folder.namedChild(name)
                    stamp.sameAttributes(result.stamp) && result.checksum(result.openRead()).contentEquals(original)
                }.getOrDefault(false)
            }
            if (!restored) throw IOException(appText(Msg.pc_check_the_file_and_restore_the, id))
            if (error is CancellationException) throw error
            throw IOException(appText(Msg.pc_replacement_incomplete_original_preserved))
        }
    }
}
