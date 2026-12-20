package com.famicombro.pocketcommander.filesystem

import com.famicombro.pocketcommander.R.string as Msg
import com.famicombro.pocketcommander.appText

import java.io.*
import java.security.MessageDigest

// Unlink before writing any private bytes. Closing the last descriptor reclaims the space.
internal fun verifiedSnapshot(directory: File, source: OperationNode, check: () -> Unit = {},
    onBytes: (Long) -> Unit = {}): RandomAccessFile {
    val path = File.createTempFile("view-", ".tmp", directory)
    val file = RandomAccessFile(path, "rw")
    try {
        if (!path.delete()) throw IOException(appText(Msg.pc_could_not_isolate_copy))
        fillVerifiedSnapshot(file, source, check, onBytes)
        return file
    } catch (e: Throwable) {
        file.close()
        throw e
    }
}

internal fun fillVerifiedSnapshot(file: RandomAccessFile, source: OperationNode, check: () -> Unit = {},
    onBytes: (Long) -> Unit = {}) {
        require(file.length() == 0L)
        val size = source.size ?: throw IOException(appText(Msg.pc_file_size_unknown))
        val digest = MessageDigest.getInstance("SHA-256")
        val bytes = ByteArray(WRITE_CHUNK)
        source.openRead().use { input ->
            var count = 0L
            while (true) {
                check()
                val n = input.read(bytes)
                if (n < 0) break
                count += n
                if (count > size) throw IOException(appText(Msg.pc_file_changed))
                file.write(bytes, 0, n)
                digest.update(bytes, 0, n)
                onBytes(n.toLong())
            }
        }
        if (file.length() != size) throw IOException(appText(Msg.pc_incomplete_copy))
        val expected = digest.digest()
        file.seek(0)
        while (true) {
            check()
            val n = file.read(bytes)
            if (n < 0) break
            digest.update(bytes, 0, n)
            onBytes(n.toLong())
        }
        if (!expected.contentEquals(digest.digest())) throw IOException(appText(Msg.pc_copy_verification_failed))
        file.seek(0)
}
