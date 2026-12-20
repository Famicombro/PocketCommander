package com.famicombro.pocketcommander.filesystem

import java.io.EOFException
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.CRC32

internal data class FileChecksums(val crc32: String, val md5: String, val sha1: String, val sha256: String)

internal fun computeChecksums(
    input: InputStream, expected: Long?, progress: (Long) -> Unit
): FileChecksums {
    val crc = CRC32()
    val md5 = MessageDigest.getInstance("MD5")
    val sha1 = MessageDigest.getInstance("SHA-1")
    val sha256 = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(64 * 1024)
    var bytes = 0L
    progress(bytes)
    while (true) {
        val count = input.read(buffer)
        if (count < 0) break
        if (count == 0) throw EOFException()
        bytes += count
        if (expected != null && bytes > expected) throw EOFException()
        crc.update(buffer, 0, count)
        md5.update(buffer, 0, count)
        sha1.update(buffer, 0, count)
        sha256.update(buffer, 0, count)
        progress(bytes)
    }
    if (expected != null && bytes != expected) throw EOFException()
    return FileChecksums(crc.value.toString(16).padStart(8, '0'), md5.hex(), sha1.hex(), sha256.hex())
}

private fun MessageDigest.hex() = buildString {
    val digits = "0123456789abcdef"
    for (byte in digest()) {
        val n = byte.toInt() and 255
        append(digits[n ushr 4])
        append(digits[n and 15])
    }
}
