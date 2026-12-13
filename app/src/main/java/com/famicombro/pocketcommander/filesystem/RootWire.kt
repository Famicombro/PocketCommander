package com.famicombro.pocketcommander.filesystem

import com.famicombro.pocketcommander.R.string as Msg
import com.famicombro.pocketcommander.appText

import android.os.ParcelFileDescriptor
import android.system.Os
import androidx.annotation.Keep
import java.io.*
import java.util.concurrent.Semaphore

private const val LIST = 1
private const val READ = 2
private const val WRITE = 3

private fun DataInputStream.frame(): ByteArray {
    val length = readInt()
    if (length !in 1..WRITE_LIMIT) throw IOException()
    return ByteArray(length).also(::readFully)
}
private const val CHUNK = 65536
internal const val ROOT_HELLO = 0x50435234

// A private, framed stdin/stdout channel. One outstanding request, bounded memory.
// The consumer can abort even a large response without draining the rest of the file.
private class Aborted : IOException()

internal fun serveReads(input: DataInputStream, output: DataOutputStream,
                        write: ((ByteArray) -> ByteArray)? = null,
                        serve: (Boolean, List<String>, Long, Long, OutputStream) -> Unit) {
    val channel = object : OutputStream() {
        override fun write(value: Int) = write(byteArrayOf(value.toByte()))
        override fun write(bytes: ByteArray, off: Int, len: Int) {
            var sent = 0
            while (sent < len) {
                val n = minOf(CHUNK, len - sent)
                output.writeInt(n)
                output.write(bytes, off + sent, n)
                output.flush()
                if (!input.readBoolean()) throw Aborted()
                sent += n
            }
        }
    }
    while (true) {
        val op = input.read()
        if (op == -1) return
        if (op == WRITE) {
            val reply = requireNotNull(write)(input.frame())
            output.writeInt(reply.size)
            output.write(reply)
            output.flush()
            continue
        }
        if (op != LIST && op != READ) throw IOException()
        val count = input.readUnsignedShort()
        if (count > 256) throw IOException()
        val parts = List(count) { input.readUTF() }
        val device = input.readLong()
        val inode = input.readLong()
        val status = try {
            validateReadPath(ReadMode.SU, parts)
            val sink = BufferedOutputStream(channel, CHUNK)
            serve(op == LIST, parts, device, inode, sink)
            sink.flush()
            0
        } catch (_: Aborted) {
            continue
        } catch (_: FileNotFoundException) {
            -2
        } catch (_: Exception) { -1 }
        output.writeInt(status)
        output.flush()
    }
}

@Keep
object RootWorker {
    @JvmStatic fun main(args: Array<String>) {
        try {
            if (Os.getuid() != 0 || Os.geteuid() != 0) return
            val input = DataInputStream(BufferedInputStream(FileInputStream(FileDescriptor.`in`)))
            val output = DataOutputStream(BufferedOutputStream(FileOutputStream(FileDescriptor.out)))
            output.writeInt(ROOT_HELLO)
            output.writeInt(Os.geteuid())
            output.flush()
            val writer = PrivilegedWriter()
            serveReads(input, output, { writer.execute(ReadMode.SU, it) }) { directory, parts, dev, ino, sink ->
                val fd = PrivilegedFiles.resolve(ReadMode.SU, parts, directory, dev, ino)
                if (directory) fd.use { PrivilegedFiles.list(it, DataOutputStream(sink), ReadMode.SU, parts) }
                else ParcelFileDescriptor.AutoCloseInputStream(fd).use { it.copyTo(sink, CHUNK) }
            }
        } catch (_: Exception) {
            // Do not log paths, names, contents or errors from the privileged process.
        }
    }
}

internal class RootReader(
    private val input: DataInputStream, private val output: DataOutputStream,
    private val alive: () -> Boolean, private val lost: () -> Unit
) : AdbReader {
    private val lock = Semaphore(1, true)

    override fun writeCommand(request: ByteArray): ByteArray {
        lock.acquire()
        try {
            checkSession()
            output.writeByte(WRITE)
            output.writeInt(request.size)
            output.write(request)
            output.flush()
            return input.frame()
        } catch (_: IOException) {
            lost()
            throw IOException(appText(Msg.pc_root_not_connected))
        } finally {
            lock.release()
        }
    }

    override fun checkSession() {
        if (!alive()) throw SecurityException(appText(Msg.pc_root_session_ended))
    }

    override fun list(parts: List<String>, device: Long, inode: Long) = request(LIST, parts, device, inode)
    override fun read(parts: List<String>, device: Long, inode: Long) = request(READ, parts, device, inode)

    private fun request(op: Int, parts: List<String>, device: Long, inode: Long): InputStream {
        validateReadPath(ReadMode.SU, parts)
        lock.acquire()
        try {
            checkSession()
            output.writeByte(op)
            output.writeShort(parts.size)
            parts.forEach(output::writeUTF)
            output.writeLong(device)
            output.writeLong(inode)
            output.flush()
        } catch (_: Exception) {
            lock.release()
            lost()
            throw IOException(appText(Msg.pc_root_not_connected))
        }
        return object : InputStream() {
            private var pending = false
            private var done = false
            private var closed = false
            private val bytes = ByteArray(CHUNK)
            private var offset = 0
            private var limit = 0

            private fun acknowledge(more: Boolean) {
                if (pending) {
                    output.writeBoolean(more)
                    output.flush()
                    pending = false
                }
            }

            override fun read(): Int {
                val one = ByteArray(1)
                return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 255
            }

            override fun read(buffer: ByteArray, start: Int, length: Int): Int {
                if (closed) throw IOException()
                if (length == 0) return 0
                if (done) return -1
                checkSession()
                if (offset == limit) {
                    try {
                        acknowledge(true)
                        limit = input.readInt()
                        offset = 0
                        if (limit !in -2..CHUNK) throw IOException()
                        if (limit > 0) {
                            input.readFully(bytes, 0, limit)
                            pending = true
                        }
                    } catch (_: IOException) {
                        done = true
                        lost()
                        throw IOException(appText(Msg.pc_root_connection_lost))
                    }
                    if (limit <= 0) {
                        done = true
                        if (limit == -2) throw FileNotFoundException(appText(Msg.pc_item_not_found))
                        if (limit < 0) throw SecurityException(appText(Msg.pc_root_cannot_read_item))
                        return -1
                    }
                }
                val n = minOf(length, limit - offset)
                bytes.copyInto(buffer, start, offset, offset + n)
                offset += n
                return n
            }

            override fun close() {
                if (closed) return
                try {
                    if (!done && !pending) read()
                    acknowledge(false)
                } catch (_: Exception) {
                    if (!done) lost()
                } finally {
                    closed = true
                    lock.release()
                }
            }
        }
    }
}
