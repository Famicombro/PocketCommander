package com.famicombro.pocketcommander.filesystem

import com.famicombro.pocketcommander.R.string as Msg
import com.famicombro.pocketcommander.appText

import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants.*
import java.io.IOException
import java.security.MessageDigest

// Only objects exclusively created by this batch can receive bytes or be cleaned up.
internal class PrivilegedWriter {
    private val batches = mutableMapOf<String, MutableMap<List<String>, WriteStamp>>()
    private val verified = mutableMapOf<String, ByteArray>()

    @Synchronized fun execute(mode: ReadMode, bytes: ByteArray): ByteArray = try {
        require(bytes.size <= WRITE_LIMIT)
        val q = WriteRequest.decode(bytes)
        checkWriteDirectory(mode, q.folder)
        val result = if (q.op == WriteOp.RELEASE) {
            batches.remove(q.batch)
            verified.remove(q.batch)
            requireNotNull(q.parent)
        } else PrivilegedFiles.resolve(mode, q.folder, true, q.parent?.dev ?: -1, q.parent?.ino ?: -1)
            .use {
                val absolute = if (mode == ReadMode.ADB) "/storage/emulated/0/Android/" else "/"
                if (Os.readlink("/proc/self/fd/${it.fd}") != absolute + q.folder.joinToString("/"))
                    throw Refusal(appText(Msg.pc_pocket_commander_unverified_folder_path))
                runRequest(it, q)
            }
        packet { writeByte(0); result.put(this) }
    } catch (_: PublicationUnavailable) {
        packet { writeByte(3) }
    } catch (_: java.nio.file.FileAlreadyExistsException) {
        packet { writeByte(1) }
    } catch (e: ErrnoException) {
        when (e.errno) {
            EEXIST -> packet { writeByte(1) }
            EACCES, EPERM -> errorReply(appText(Msg.pc_system_denied_access_errno, e.errno))
            EROFS -> errorReply(appText(Msg.pc_file_system_is_read_only))
            ENOSPC -> errorReply(appText(Msg.pc_not_enough_space))
            else -> errorReply(appText(Msg.pc_file_system_error_errno, e.errno))
        }
    } catch (e: Refusal) {
        errorReply(e.reason)
    } catch (_: SecurityException) {
        errorReply(appText(Msg.pc_access_denied_or_item_identity_unverified))
    } catch (_: Exception) {
        errorReply(appText(Msg.pc_item_changed_or_cannot_be_written))
    }

    private class Refusal(val reason: String) : Exception()
    private fun errorReply(text: String) = packet { writeByte(2); writeUTF(text) }

    private fun stamp(fd: ParcelFileDescriptor): WriteStamp {
        val s = Os.fstat(fd.fileDescriptor)
        require(S_ISDIR(s.st_mode) || S_ISREG(s.st_mode) && s.st_nlink == 1L)
        val label = String(Os.getxattr("/proc/self/fd/${fd.fd}", "security.selinux")).trimEnd('\u0000')
        if (label.isBlank() || s.st_ino <= 0) throw Refusal(appText(Msg.pc_pocket_commander_selinux_context_or_inode))
        return WriteStamp(s.st_dev, s.st_ino, s.st_uid, s.st_gid, s.st_mode, label, s.st_size, s.st_mtime)
    }

    private fun open(path: String, flags: Int): ParcelFileDescriptor {
        val fd = Os.open(path, flags or O_NOFOLLOW or O_NONBLOCK, 0x1b0)
        return try { ParcelFileDescriptor.dup(fd) } finally { Os.close(fd) }
    }

    private fun inspect(path: String) = open(path, O_RDONLY).use(::stamp)

    private fun verify(path: String, expected: WriteStamp, hash: ByteArray) {
        val fd = open(path, O_RDONLY)
        fd.use {
            require(stamp(fd) == expected)
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(WRITE_CHUNK)
            var size = 0L
            while (true) {
                val n = Os.read(fd.fileDescriptor, buffer, 0, buffer.size)
                if (n <= 0) break
                size += n
                require(size <= expected.size)
                digest.update(buffer, 0, n)
            }
            require(size == expected.size && hash.contentEquals(digest.digest()) && stamp(fd) == expected)
        }
    }

    private fun runRequest(dir: ParcelFileDescriptor, q: WriteRequest): WriteStamp {
        val parent = stamp(dir)
        val base = "/proc/self/fd/${dir.fd}"
        if (!S_ISDIR(parent.mode)) throw Refusal(appText(Msg.pc_destination_is_not_a_folder))
        if (!Os.access(base, W_OK or X_OK)) throw Refusal(appText(Msg.pc_system_denied_write_access_to_folder))
        require(q.parent?.sameNode(parent) ?: (q.op == WriteOp.PROBE))
        if (q.op == WriteOp.PROBE) return parent
        if (q.op == WriteOp.SYNC_DIRECTORY) {
            Os.fsync(dir.fileDescriptor)
            return parent
        }
        fun child(name: String): String {
            validateOperationName(name)
            require(!name.endsWith('.') && !name.endsWith(' ') && name.toByteArray().size <= 255)
            return "$base/$name"
        }
        val path = child(q.name)
        val key = q.folder + q.name
        fun validateChild(s: WriteStamp) {
            s.emulatedChildMismatch(parent, S_ISDIR(s.mode))?.let { throw Refusal(appText(Msg.pc_pocket_commander, it)) }
        }
        if (q.op == WriteOp.INSPECT) return inspect(path).also(::validateChild)
        if (q.op == WriteOp.REMOVE) {
            val expected = requireNotNull(q.expected)
            validateChild(expected)
            val actual = inspect(path)
            if (actual != expected || !stamp(dir).sameNode(parent))
                throw Refusal(appText(Msg.pc_item_changed_before_deletion))
            // Never recurse in the service. Only an empty directory or a single checked file.
            Os.remove(path)
            return actual
        }
        val owned = batches.getOrPut(q.batch) { mutableMapOf() }
        when (q.op) {
            WriteOp.FILE, WriteOp.DIRECTORY -> {
                if (q.op == WriteOp.FILE && q.temporary.isNotEmpty()) {
                    try {
                        Os.lstat(child(q.temporary))
                        throw java.nio.file.FileAlreadyExistsException(q.temporary)
                    } catch (error: ErrnoException) {
                        if (error.errno != ENOENT) throw error
                    }
                }
                val directory = q.op == WriteOp.DIRECTORY
                val created = if (directory) {
                    Os.mkdir(path, 0x1f8)
                    inspect(path)
                } else open(path, O_CREAT or O_EXCL or O_WRONLY).use(::stamp)
                created.emulatedChildMismatch(parent, directory)?.let { reason ->
                    throw Refusal(appText(Msg.pc_pocket_commander, reason))
                }
                owned[key] = created
                return created
            }
            WriteOp.VERIFY, WriteOp.SWAP -> {
                val old = requireNotNull(q.expected)
                val temp = child(q.temporary)
                val tempKey = q.folder + q.temporary
                val staged = requireNotNull(owned[tempKey])
                validateChild(old)
                old.replacementMismatch(staged)?.let { throw Refusal(appText(Msg.pc_replacement_blocked_attribute_mismatch, it)) }
                require(q.payload.size == 64 && S_ISREG(old.mode) && old.ino != staged.ino && key !in owned)
                if (q.op == WriteOp.VERIFY) {
                    verify(temp, staged, q.payload.copyOfRange(32, 64))
                    verify(path, old, q.payload.copyOfRange(0, 32))
                    verified[q.batch] = q.copy(op = WriteOp.SWAP).encode()
                    return staged
                }
                // A fresh round trip checks permission and cancellation after the long reads.
                require(q.encode().contentEquals(verified.remove(q.batch)))
                require(inspect(temp) == staged && inspect(path) == old && stamp(dir).sameNode(parent))
                Os.rename(temp, path)
                owned.remove(tempKey)
                return inspect(path).also { require(it == staged) }
            }
            else -> Unit
        }
        val current = requireNotNull(owned[key])
        validateChild(current)
        require(current.sameNode(requireNotNull(q.expected)))
        if (q.op == WriteOp.PUBLISH) {
            require(S_ISREG(current.mode) && inspect(path) == current && current == q.expected)
            val finalPath = child(q.temporary)
            require(q.temporary != q.name)
            publishExclusive(path, finalPath, { Os.fsync(dir.fileDescriptor) }) {
                // Only this publication step may temporarily have two links to our sealed inode.
                val st = Os.lstat(it)
                require(S_ISREG(st.st_mode) && st.st_dev == current.dev && st.st_ino == current.ino &&
                    st.st_nlink in 1L..2L && st.st_size == current.size)
            }
            owned.remove(key)
            owned[q.folder + q.temporary] = current
            return inspect(finalPath).also { require(it == current) }
        }
        if (q.op == WriteOp.CLEANUP) {
            val actual = inspect(path)
            require(if (S_ISDIR(current.mode)) current.sameNode(actual) else current == actual)
            Os.remove(path)
            owned.remove(key)
            return actual
        }
        require(S_ISREG(current.mode) && current.size == q.offset)
        return open(path, O_WRONLY or O_APPEND).use { fd ->
            require(stamp(fd) == current)
            try {
                when (q.op) {
                    WriteOp.APPEND -> {
                        val space = Os.fstatvfs(fd.fileDescriptor)
                        require(space.f_frsize > 0)
                        if (space.f_bavail < (q.payload.size + space.f_frsize - 1) / space.f_frsize)
                            throw ErrnoException("write", ENOSPC)
                        var pos = 0
                        while (pos < q.payload.size) {
                            val n = Os.write(fd.fileDescriptor, q.payload, pos, q.payload.size - pos)
                            if (n <= 0) throw IOException()
                            pos += n
                        }
                    }
                    WriteOp.SEAL -> Os.fsync(fd.fileDescriptor)
                    else -> throw SecurityException()
                }
            } finally {
                owned[key] = stamp(fd)
            }
            owned.getValue(key).also { require(it.sameNode(current) && it.size == q.offset + q.payload.size) }
        }
    }
}
