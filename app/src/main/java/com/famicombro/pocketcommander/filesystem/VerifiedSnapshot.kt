package com.famicombro.pocketcommander.filesystem

import java.io.*
import java.security.MessageDigest

// Unlink before writing any private bytes. Closing the last descriptor reclaims the space.
internal fun verifiedSnapshot(directory: File, source: OperationNode, check: () -> Unit = {}): RandomAccessFile {
    val path = File.createTempFile("view-", ".tmp", directory)
    val file = RandomAccessFile(path, "rw")
    try {
        if (!path.delete()) throw IOException("Не удалось изолировать копию")
        fillVerifiedSnapshot(file, source, check)
        return file
    } catch (e: Throwable) {
        file.close()
        throw e
    }
}

internal fun fillVerifiedSnapshot(file: RandomAccessFile, source: OperationNode, check: () -> Unit = {}) {
        require(file.length() == 0L)
        val size = source.size ?: throw IOException("Неизвестен размер файла")
        val digest = MessageDigest.getInstance("SHA-256")
        val bytes = ByteArray(WRITE_CHUNK)
        source.openRead().use { input ->
            var count = 0L
            while (true) {
                check()
                val n = input.read(bytes)
                if (n < 0) break
                count += n
                if (count > size) throw IOException("Файл изменился")
                file.write(bytes, 0, n)
                digest.update(bytes, 0, n)
            }
        }
        if (file.length() != size) throw IOException("Неполная копия")
        val expected = digest.digest()
        file.seek(0)
        while (true) {
            check()
            val n = file.read(bytes)
            if (n < 0) break
            digest.update(bytes, 0, n)
        }
        if (!expected.contentEquals(digest.digest())) throw IOException("Ошибка проверки копии")
        file.seek(0)
}
