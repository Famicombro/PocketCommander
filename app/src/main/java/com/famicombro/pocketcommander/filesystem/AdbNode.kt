package com.famicombro.pocketcommander.filesystem

import com.famicombro.pocketcommander.R.string as Msg
import com.famicombro.pocketcommander.appText

import android.os.ParcelFileDescriptor
import com.famicombro.pocketcommander.model.FileItem
import com.famicombro.pocketcommander.model.LocalResource
import java.io.DataInputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal const val MISSING_ENTRY = "PC_ENTRY_MISSING"

internal interface AdbReader {
    fun writeCommand(request: ByteArray): ByteArray = throw SecurityException()
    fun checkSession()
    fun list(parts: List<String>, device: Long, inode: Long): InputStream
    fun read(parts: List<String>, device: Long, inode: Long): InputStream
}

private class BinderReader(private val mode: ReadMode) : AdbReader {
    private val service = AdbSession.service(mode)
    override fun writeCommand(request: ByteArray): ByteArray = service.writeCommand(request)
    override fun checkSession() {
        if (AdbSession.service(mode) !== service) throw SecurityException(appText(Msg.pc_shizuku_session_changed))
    }

    override fun list(parts: List<String>, device: Long, inode: Long): InputStream =
        ParcelFileDescriptor.AutoCloseInputStream(service.list(parts.toTypedArray(), device, inode)
            ?: throw IOException(appText(Msg.pc_folder_unavailable)))

    override fun read(parts: List<String>, device: Long, inode: Long): InputStream =
        ParcelFileDescriptor.AutoCloseInputStream(service.read(parts.toTypedArray(), device, inode)
            ?: throw IOException(appText(Msg.pc_file_unavailable)))
}

internal class AdbNode private constructor(
    private val service: AdbReader,
    val mode: ReadMode,
    val parts: List<String>,
    override val isDirectory: Boolean,
    override val size: Long?,
    override val lastModified: Long?,
    private val device: Long,
    private val inode: Long,
    private val removalToken: Any? = null
) : OperationNode {
    companion object {
        fun directory(parts: List<String>, reader: AdbReader? = null, mode: ReadMode = ReadMode.ADB): AdbNode {
            validateReadPath(mode, parts)
            val transport = reader ?: if (mode == ReadMode.SU) RootSession.reader() else BinderReader(mode)
            return AdbNode(transport, mode, parts, true, null, null, -1, -1)
        }

        suspend fun list(parts: List<String>, mode: ReadMode): Result<List<FileItem>> = withContext(Dispatchers.IO) {
            val job = currentCoroutineContext()
            try {
                Result.success(directory(parts, mode = mode).entries(strict = false) { job.ensureActive() }.map {
                    FileItem(LocalResource(it.identity, it.name, it.isDirectory, null, it.size, it.lastModified))
                })
            } catch (e: CancellationException) {
                throw e
            } catch (e: IllegalStateException) {
                Result.failure(if (e.message == MISSING_ENTRY)
                    java.io.FileNotFoundException(appText(Msg.pc_folder_not_found)) else IOException(appText(Msg.pc_service_error)))
            } catch (e: Exception) { Result.failure(e) }
        }
    }

    override val name get() = parts.lastOrNull() ?: "/"
    override val identity = "$mode:$device:$inode/" + parts.joinToString("/")
    override val creationTime: Long? = null
    override val address = privilegedAddress(mode, parts)

    private fun checkSession() = service.checkSession()
    fun send(request: WriteRequest): WriteStamp {
        checkSession()
        val response = try {
            service.writeCommand(request.encode())
        } catch (_: android.os.RemoteException) {
            throw IOException(appText(Msg.pc_no_response_from_shizuku, request.op))
        }
        return try {
            decodeWriteResult(response)
        } catch (collision: java.nio.file.FileAlreadyExistsException) {
            throw collision
        } catch (error: IOException) {
            throw IOException("${error.message} [$mode/${request.op}]", error)
        }
    }

    fun child(name: String, directory: Boolean, stamp: WriteStamp) =
        AdbNode(service, mode, parts + name, directory, stamp.size.takeUnless { directory },
            stamp.modified * 1000, stamp.dev, stamp.ino)

    override fun capabilities(): ProviderAccess {
        checkSession()
        val actions = buildSet {
            add(if (isDirectory) Ability.LIST else Ability.READ)
            if (isDirectory && writePermits.canWriteIn(mode, parts)) {
                add(Ability.CREATE_DIRECTORY)
                add(Ability.WRITE)
            }
            if (writePermits.canWriteIn(mode, parts.dropLast(1))) {
                add(Ability.DELETE)
                add(Ability.RENAME)
                if (!isDirectory) add(Ability.SAFE_REPLACE)
            }
        }
        return ProviderAccess(if (mode == ReadMode.SU) ProviderKind.ROOT else ProviderKind.SHIZUKU,
            actions, if (actions.size > 1) Grant.READ_WRITE else Grant.READ_ONLY)
    }

    private fun entries(strict: Boolean, checkCancellation: () -> Unit): List<AdbNode> {
        checkSession()
        if (!isDirectory) throw IOException(appText(Msg.pc_not_a_folder))
        val result = mutableListOf<AdbNode>()
        DataInputStream(service.list(parts, device, inode).buffered()).use { input ->
            while (input.readBoolean()) {
                checkCancellation()
                if (result.size % 256 == 0) checkSession()
                val child = input.readUTF()
                if (child.isEmpty()) {
                    if (strict) throw IOException(appText(Msg.pc_folder_contains_links_or_inaccessible_items))
                    continue
                }
                validateOperationName(child)
                val directory = input.readBoolean()
                val length = input.readLong()
                result.add(AdbNode(service, mode, parts + child, directory, length.takeUnless { directory },
                    input.readLong(), input.readLong(), input.readLong(), removalToken))
            }
        }
        checkSession()
        return result
    }

    fun listedChildren(): List<OperationNode> = entries(strict = false) {}
    override fun children(): List<OperationNode> = entries(strict = true) {}

    override fun openRead(): InputStream {
        checkSession()
        if (isDirectory) throw IOException(appText(Msg.pc_a_folder_is_selected))
        return object : FilterInputStream(service.read(parts, device, inode)) {
            private var remaining = 0
            private fun guard() {
                if (remaining <= 0) {
                    checkSession()
                    remaining = 256 * 1024
                }
            }
            override fun read(): Int {
                guard()
                remaining--
                return super.read().also { if (it == -1) checkSession() }
            }
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                guard()
                return super.read(buffer, offset, length).also {
                    if (it < 0) checkSession() else remaining -= it
                }
            }
        }
    }

    private fun denied(): Nothing = throw SecurityException(appText(Msg.pc_folder_is_read_only))
    override fun openWrite() = denied()
    override fun create(name: String, directory: Boolean) = denied()
    fun requireRemovalPermit() = writePermits.require(mode, removalToken)
    fun forRemoval(token: Any?): AdbNode {
        writePermits.require(mode, token)
        checkWriteDirectory(mode, parts.dropLast(1))
        return AdbNode(service, mode, parts, isDirectory, size, lastModified, device, inode, token)
    }

    private var removal: WriteRequest? = null
    override fun checkDeletion() {
        writePermits.require(mode, removalToken)
        val folder = parts.dropLast(1)
        checkWriteDirectory(mode, folder)
        val probe = WriteRequest(WriteOp.PROBE, java.util.UUID.randomUUID().toString(), folder)
        val parent = send(probe)
        val request = probe.copy(op = WriteOp.INSPECT, parent = parent, name = name)
        val actual = send(request)
        if (device != actual.dev || inode != actual.ino || isDirectory != (actual.mode and 0xf000 == 0x4000) ||
            !isDirectory && (size != actual.size || lastModified != actual.modified * 1000))
            throw IOException(appText(Msg.pc_item_changed_refresh_the_list))
        removal = request.copy(op = WriteOp.REMOVE, expected = actual)
    }

    override fun deleteEmpty() {
        writePermits.require(mode, removalToken)
        val request = removal ?: denied()
        val current = if (isDirectory) {
            // Removing the children changes the directory's size and modification time.
            val now = send(request.copy(op = WriteOp.INSPECT))
            if (!now.sameNode(requireNotNull(request.expected))) throw IOException(appText(Msg.pc_folder_changed))
            request.copy(expected = now)
        } else request
        writePermits.require(mode, removalToken)
        send(current)
        removal = null
    }
}
