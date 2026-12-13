package com.famicombro.pocketcommander.filesystem

import com.famicombro.pocketcommander.R.string as Msg
import com.famicombro.pocketcommander.appText

import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import java.io.DataOutputStream
import java.io.File

internal enum class ReadMode(val uid: Int) { ADB(2000), SHIZUKU_ROOT(0), SU(0) }

internal fun validateReadPath(mode: ReadMode, parts: List<String>) {
    if (mode == ReadMode.ADB) return validateAdbPath(parts)
    if (parts.size > 256 || parts.firstOrNull() in setOf("proc", "sys", "dev")) throw SecurityException()
    if (parts.size >= 3 && parts[2] != "0" &&
        (parts[0] == "data" && parts[1] in setOf("user", "user_de", "media") ||
            parts[0] == "storage" && parts[1] == "emulated")) throw SecurityException()
    parts.forEach(::validateOperationName)
}

// Both transports use the same read-only executor. No caller-supplied path reaches a shell.
internal object PrivilegedFiles {
    private fun open(path: String, directory: Boolean): ParcelFileDescriptor {
        val flags = OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK
        val fd = Os.open(path, flags, 0)
        return try {
            val mode = Os.fstat(fd).st_mode
            if (if (directory) !OsConstants.S_ISDIR(mode) else !OsConstants.S_ISREG(mode)) throw SecurityException()
            ParcelFileDescriptor.dup(fd)
        } finally { Os.close(fd) }
    }

    private fun canonicalParts(parts: List<String>): List<String> {
        // Some ROMs expose one of these two exact aliases as a link. Never follow an arbitrary target.
        val legacy = listOf("data", "data")
        val current = listOf("data", "user", "0")
        for ((from, to) in listOf(legacy to current, current to legacy)) {
            if (parts.take(from.size) == from) {
                val path = "/" + from.joinToString("/")
                if (OsConstants.S_ISLNK(Os.lstat(path).st_mode)) {
                    if (Os.readlink(path) != "/" + to.joinToString("/")) throw SecurityException()
                    return to + parts.drop(from.size)
                }
            }
        }
        return parts
    }

    fun resolve(mode: ReadMode, requested: List<String>, directory: Boolean, device: Long, inode: Long): ParcelFileDescriptor {
        if (Os.getuid() != mode.uid || Os.geteuid() != mode.uid) throw SecurityException()
        validateReadPath(mode, requested)
        val adb = mode == ReadMode.ADB
        val parts = if (adb) requested else canonicalParts(requested)
        if (!directory && parts.size < (if (adb) 2 else 1)) throw SecurityException()
        var current = open(if (adb) "/storage/emulated/0/Android" else "/", true)
        try {
            for ((index, name) in parts.withIndex()) {
                current = current.use {
                    open("/proc/self/fd/${it.fd}/$name", directory || index < parts.lastIndex)
                }
            }
            if (!directory || device != -1L) {
                val info = Os.fstat(current.fileDescriptor)
                if (info.st_dev != device || info.st_ino != inode) throw SecurityException()
            }
            return current
        } catch (e: Exception) {
            current.close()
            if (e is android.system.ErrnoException && e.errno == OsConstants.ENOENT)
                throw java.io.FileNotFoundException(appText(Msg.pc_item_not_found))
            throw SecurityException(appText(Msg.pc_item_changed_or_unavailable))
        }
    }

    fun list(folder: ParcelFileDescriptor, out: DataOutputStream, mode: ReadMode, parts: List<String>) {
        val base = "/proc/self/fd/${folder.fd}"
        val names = File(base).list() ?: throw SecurityException()
        for (name in names) {
            val stat = try {
                validateReadPath(mode, parts + name)
                Os.lstat("$base/$name")
            } catch (_: Exception) { null }
            if (stat == null || !OsConstants.S_ISDIR(stat.st_mode) && !OsConstants.S_ISREG(stat.st_mode)) {
                // Browsing omits non-regular entries. A recursive backup must fail closed.
                out.writeBoolean(true)
                out.writeUTF("")
                continue
            }
            out.writeBoolean(true)
            out.writeUTF(name)
            out.writeBoolean(OsConstants.S_ISDIR(stat.st_mode))
            out.writeLong(stat.st_size)
            out.writeLong(stat.st_mtime * 1000)
            out.writeLong(stat.st_dev)
            out.writeLong(stat.st_ino)
        }
        out.writeBoolean(false)
    }
}
