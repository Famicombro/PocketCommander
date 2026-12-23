package com.famicombro.pocketcommander.filesystem

import com.famicombro.pocketcommander.R.string as Msg
import com.famicombro.pocketcommander.appText

import java.io.*
import java.nio.file.FileAlreadyExistsException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal const val WRITE_LIMIT = 128 * 1024
internal const val WRITE_CHUNK = 64 * 1024

// The permit is bound to the exact transport generation, never persisted.
internal class WritePermits {
    private val grants = MutableStateFlow<Map<ReadMode, Any>>(emptyMap())
    val state = grants.asStateFlow()
    @Synchronized fun enable(mode: ReadMode) { grants.value = grants.value + (mode to Any()) }
    @Synchronized fun disable(mode: ReadMode) { grants.value = grants.value - mode }
    fun canWriteIn(mode: ReadMode, parts: List<String>): Boolean {
        if (mode !in grants.value) return false
        return try {
            checkWriteDirectory(mode, parts)
            true
        } catch (_: SecurityException) { false }
          catch (_: IOException) { false }
    }
    fun require(mode: ReadMode, token: Any?) {
        if (token == null || grants.value[mode] !== token) throw SecurityException(appText(Msg.pc_writing_disabled_or_session_changed))
    }
}

internal val writePermits = WritePermits()
private val packagePattern = Regex("[a-zA-Z][a-zA-Z0-9_]*(?:\\.[a-zA-Z][a-zA-Z0-9_]*)+")

internal fun checkWriteDirectory(mode: ReadMode, parts: List<String>) {
    validateReadPath(mode, parts)
    val prefix = if (mode == ReadMode.ADB) listOf("data")
        else listOf("storage", "emulated", "0", "Android", "data")
    if (parts.take(prefix.size) != prefix || parts.size < prefix.size + 2 ||
        !packagePattern.matches(parts[prefix.size]) || parts[prefix.size + 1] != "files" ||
        parts.any { it.toByteArray().size > 255 || it.endsWith(' ') || it.endsWith('.') })
        throw SecurityException(appText(Msg.pc_writing_is_allowed_only_in_android))
}

internal data class WriteStamp(val dev: Long, val ino: Long, val uid: Int, val gid: Int,
    val mode: Int, val label: String, val size: Long, val modified: Long) {
    fun replacementMismatch(other: WriteStamp): String? = when {
        uid != other.uid -> appText(Msg.pc_owner_uid)
        gid != other.gid -> appText(Msg.pc_group_gid)
        mode != other.mode -> appText(Msg.pc_type_or_permissions)
        label.isBlank() || label != other.label -> appText(Msg.pc_selinux_context)
        else -> null
    }
    fun sameAttributes(other: WriteStamp) = replacementMismatch(other) == null
    fun sameNode(other: WriteStamp) = dev == other.dev && ino == other.ino && sameAttributes(other)
    fun put(out: DataOutputStream) = with(out) {
        writeLong(dev); writeLong(ino); writeInt(uid); writeInt(gid); writeInt(mode)
        writeUTF(label); writeLong(size); writeLong(modified)
    }
    companion object {
        fun get(input: DataInputStream) = with(input) {
            WriteStamp(readLong(), readLong(), readInt(), readInt(), readInt(), readUTF(), readLong(), readLong())
        }
    }
}

// Scoped by checkWriteDirectory. Compare attributes only against the object's own
// snapshot (sameNode) or the original file during replacement (replacementMismatch).
internal fun WriteStamp.emulatedChildMismatch(parent: WriteStamp, directory: Boolean): String? = when {
    dev != parent.dev -> appText(Msg.pc_different_volume)
    mode and 0xf000 != (if (directory) 0x4000 else 0x8000) -> appText(Msg.pc_incorrect_item_type)
    else -> null
}

internal enum class WriteOp { PROBE, INSPECT, FILE, DIRECTORY, APPEND, SEAL, CLEANUP, VERIFY, SWAP, RELEASE, REMOVE, SYNC_DIRECTORY, PUBLISH }
internal data class WriteRequest(
    val op: WriteOp, val batch: String, val folder: List<String>, val parent: WriteStamp? = null,
    val name: String = "", val expected: WriteStamp? = null, val temporary: String = "",
    val offset: Long = 0, val payload: ByteArray = byteArrayOf()
) {
    fun encode(): ByteArray = packet {
        writeByte(op.ordinal); writeUTF(batch); writeShort(folder.size); folder.forEach(::writeUTF)
        writeBoolean(parent != null); parent?.put(this)
        writeUTF(name); writeBoolean(expected != null); expected?.put(this)
        writeUTF(temporary); writeLong(offset); writeInt(payload.size); write(payload)
    }

    companion object {
        fun decode(bytes: ByteArray): WriteRequest = DataInputStream(bytes.inputStream()).use {
            val op = WriteOp.entries[it.readUnsignedByte()]
            val batch = it.readUTF()
            val count = it.readUnsignedShort()
            require(count <= 256 && batch.length == 36)
            val path = List(count) { _ -> it.readUTF() }
            val parent = if (it.readBoolean()) WriteStamp.get(it) else null
            val name = it.readUTF()
            val stamp = if (it.readBoolean()) WriteStamp.get(it) else null
            val temporary = it.readUTF()
            val offset = it.readLong()
            val n = it.readInt()
            require(n in 0..WRITE_CHUNK && it.available() == n)
            WriteRequest(op, batch, path, parent, name, stamp, temporary, offset, ByteArray(n).also(it::readFully))
        }
    }
}

internal fun packet(encode: DataOutputStream.() -> Unit): ByteArray = ByteArrayOutputStream().apply {
    DataOutputStream(this).use(encode)
}.toByteArray().also { require(it.size <= WRITE_LIMIT) }

internal fun interface WritePort {
    fun call(request: WriteRequest): WriteStamp
}

internal fun decodeWriteResult(bytes: ByteArray): WriteStamp = DataInputStream(bytes.inputStream()).use {
    when (it.readUnsignedByte()) {
        0 -> WriteStamp.get(it)
        3 -> throw PublicationUnavailable()
        1 -> throw FileAlreadyExistsException(appText(Msg.pc_item_already_exists))
        else -> throw IOException(com.famicombro.pocketcommander.workerError(it.readUTF()))
    }
}
