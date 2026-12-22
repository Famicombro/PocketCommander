package com.famicombro.pocketcommander.filesystem

import com.famicombro.pocketcommander.R.string as Msg
import com.famicombro.pocketcommander.appText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.*
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.coroutines.CoroutineContext

private object RarNative {
    init { System.loadLibrary("pocketrar") }
    external fun open(path: String, list: Boolean, flags: LongArray): Long
    external fun next(id: Long, metadata: LongArray): String?
    external fun process(id: Long, sink: OutputStream?, size: Long): Boolean
    external fun close(id: Long)
}

private fun badRar(): Nothing = throw IOException(appText(Msg.rar_error))

internal object RarArchive : ArchiveFormat {
    override val extension = "rar"

    override suspend fun create(file: File, sources: List<OperationNode>, observer: OperationObserver?, level: Compression) {
        throw IOException(appText(Msg.pc_archive_is_read_only))
    }

    override suspend fun <T> read(
        file: File, use: suspend (ArchiveEntry, (ArchiveEntry, String) -> OperationNode) -> T
    ): T {
        val context = currentCoroutineContext()
        val records = mutableMapOf<ArchiveEntry, Int>()
        val index = ZipArchive.ArchiveIndex(records)
        val meta = LongArray(3)
        val list = RarNative.open(file.path, true, meta)
        if (list == 0L) badRar()
        try {
            var position = 0
            while (true) {
                context.ensureActive()
                val name = next(list, meta) ?: break
                val directory = meta[1] != 0L
                if (directory && meta[0] != 0L || !directory && name.endsWith('/')) badRar()
                index.add(name, directory, meta[0], meta[2], position++)
                if (!RarNative.process(list, null, 0)) badRar()
            }
        } finally {
            RarNative.close(list)
        }
        val cursor = Cursor(file, context)
        try {
            return use(index.root) { entry, name ->
                ArchiveReadNode(entry, name, false) { record ->
                    cursor.open(records.getValue(record), record)
                }
            }
        } finally {
            cursor.close()
        }
    }

    private fun next(handle: Long, meta: LongArray): String? =
        try { RarNative.next(handle, meta) } catch (_: IOException) { badRar() }

    // One sequential stream per private snapshot. Rewind only on backwards access or failure.
    private class Cursor(val file: File, val context: CoroutineContext) {
        private val executor = Executors.newSingleThreadExecutor { Thread(it, "Pocket-RAR") }
        private var handle = 0L
        private var position = 0
        private var solid = false
        private val meta = LongArray(3)
        private var active: EntryInput? = null

        private fun reset() {
            if (handle != 0L) RarNative.close(handle)
            handle = 0
            position = 0
        }

        fun close() {
            active?.close()
            executor.shutdown()
            reset()
        }

        fun open(target: Int, record: ArchiveEntry): InputStream {
            active?.close()
            context.ensureActive()
            return EntryInput(context, executor) { sink ->
                try {
                    if (target < position) reset()
                    if (handle == 0L) {
                        handle = RarNative.open(file.path, false, meta)
                        if (handle == 0L) badRar()
                        solid = meta[0] != 0L
                    }
                    while (position <= target) {
                        sink.checkActive()
                        val path = next(handle, meta) ?: badRar()
                        val selected = position == target
                        if (selected && (path != record.path.joinToString("/") || meta[0] != record.size)) badRar()
                        sink.forward = selected
                        // Test skipped solid members as well so their callbacks can observe cancellation.
                        val output = if (selected || solid && meta[1] == 0L) sink else null
                        if (!RarNative.process(handle, output, meta[0])) badRar()
                        position++
                    }
                } catch (error: Throwable) {
                    reset()
                    throw error
                }
            }.also { active = it }
        }
    }

    // Bridge push-based native output to OperationNode.openRead with bounded backpressure.
    private class EntryInput(val context: CoroutineContext, executor: ExecutorService, decode: (Sink) -> Unit) : InputStream() {
        private val queue = ArrayBlockingQueue<ByteArray>(4)
        @Volatile private var closed = false
        @Volatile private var finished = false
        private var failure: Throwable? = null
        private var block = ByteArray(0)
        private var offset = 0

        inner class Sink : OutputStream() {
            var forward = false
            fun checkActive() {
                context.ensureActive()
                if (closed) throw CancellationException()
            }
            override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
            override fun write(bytes: ByteArray, off: Int, len: Int) {
                checkActive()
                if (!forward || len == 0) return
                val copy = bytes.copyOfRange(off, off + len)
                while (!queue.offer(copy, 50, TimeUnit.MILLISECONDS)) checkActive()
            }
        }

        private val worker = executor.submit {
            try {
                decode(Sink())
            } catch (error: Throwable) {
                failure = error
            } finally {
                finished = true
                queue.offer(ByteArray(0))
            }
        }

        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 255
        }

        override fun read(bytes: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            while (offset == block.size) {
                context.ensureActive()
                if (closed) badRar()
                if (finished && queue.isEmpty()) {
                    failure?.let { throw it }
                    return -1
                }
                block = queue.poll(50, TimeUnit.MILLISECONDS) ?: continue
                offset = 0
            }
            val count = minOf(len, block.size - offset)
            block.copyInto(bytes, off, offset, offset + count)
            offset += count
            return count
        }

        override fun close() {
            closed = true
            var interrupted = false
            while (!worker.isDone) {
                try { worker.get() } catch (_: InterruptedException) { interrupted = true }
            }
            if (interrupted) Thread.currentThread().interrupt()
        }
    }
}
