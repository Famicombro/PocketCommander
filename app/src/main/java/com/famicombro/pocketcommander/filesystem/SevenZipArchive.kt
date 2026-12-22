package com.famicombro.pocketcommander.filesystem

import com.famicombro.pocketcommander.R.string as Msg
import com.famicombro.pocketcommander.appText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.apache.commons.compress.archivers.sevenz.*
import org.tukaani.xz.LZMA2Options
import java.io.*
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel
import java.nio.file.Files
import java.util.Date

internal object SevenZipArchive : ArchiveFormat {
    override val extension = "7z"

    private inline fun <T> decode(block: () -> T): T = try {
        block()
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (error: Exception) {
        throw IOException(appText(Msg.browser_archive_read_error), error)
    }

    override suspend fun <T> read(
        file: File, use: suspend (ArchiveEntry, (ArchiveEntry, String) -> OperationNode) -> T
    ): T {
        val context = currentCoroutineContext()
        return Files.newByteChannel(file.toPath()).use { channel ->
            // Skipping earlier streams in a solid block also needs cancellation.
            val cancellable = object : SeekableByteChannel by channel {
                override fun read(dst: ByteBuffer): Int {
                    context.ensureActive()
                    return channel.read(dst)
                }
            }
            decode {
                SevenZFile.builder().setSeekableByteChannel(cancellable).setMaxMemoryLimitKiB(32768).get()
            }.use { archive ->
                val records = mutableMapOf<ArchiveEntry, Int>()
                val index = ZipArchive.ArchiveIndex(records)
                val entries = mutableListOf<SevenZArchiveEntry>()
                for (entry in archive.entries) {
                    context.ensureActive()
                    if (entry.isAntiItem || entry.name == null || entry.size < 0 ||
                        (entry.isDirectory && entry.size != 0L) || (!entry.hasStream() && entry.size > 0)
                    ) throw IOException(appText(Msg.browser_archive_read_error))
                    index.add(entry.name, entry.isDirectory, entry.size,
                        if (entry.hasLastModifiedDate) entry.lastModifiedDate.time else 0L, entries.size)
                    entries.add(entry)
                }
                // A single decoder belongs to this snapshot. Never schedule parallel ZIP workers.
                var cursor = -1
                use(index.root) { entry, name ->
                    ArchiveReadNode(entry, name, false) { record ->
                        val position = records.getValue(record)
                        val stream = decode {
                            val input = if (position == cursor + 1) {
                                check(archive.nextEntry === entries[position])
                                object : InputStream() {
                                    override fun read() = archive.read()
                                    override fun read(b: ByteArray, off: Int, len: Int) = archive.read(b, off, len)
                                }
                            } else archive.getInputStream(entries[position])
                            cursor = position
                            input
                        }
                        object : FilterInputStream(stream) {
                            private var remaining = entries[position].size
                            private fun checked(n: Int): Int {
                                if (n > 0) remaining -= n
                                if (remaining < 0 || (n < 0 && remaining != 0L))
                                    throw IOException(appText(Msg.pc_invalid_zip_entry_size))
                                return n
                            }
                            override fun read(): Int = decode {
                                val result = super.read()
                                checked(if (result < 0) -1 else 1)
                                result
                            }
                            override fun read(b: ByteArray, off: Int, len: Int) =
                                decode { checked(super.read(b, off, len)) }
                            override fun close() = Unit // Decoder and solid data stream are owned by SevenZFile.
                        }
                    }
                }
            }
        }
    }

    override suspend fun create(file: File, sources: List<OperationNode>, observer: OperationObserver?, level: Compression) {
        SevenZOutputFile(file).use { archive ->
            if (level == Compression.NONE) archive.setContentCompression(SevenZMethod.COPY)
            else {
                val options = LZMA2Options(when (level) {
                    Compression.FAST -> 1
                    Compression.NORMAL -> 3
                    else -> 5
                })
                options.dictSize = when (level) {
                    Compression.FAST -> 256 * 1024
                    Compression.NORMAL -> 1024 * 1024
                    else -> 2 * 1024 * 1024
                }
                archive.setContentMethods(listOf(SevenZMethodConfiguration(SevenZMethod.LZMA2, options)))
            }
            val output = object : OutputStream() {
                override fun write(b: Int) = archive.write(b)
                override fun write(b: ByteArray, off: Int, len: Int) = archive.write(b, off, len)
            }
            ZipArchive.writeEntries(sources, observer, output, {}, { node, path ->
                val entry = SevenZArchiveEntry()
                entry.name = path.removeSuffix("/")
                entry.isDirectory = node.isDirectory
                node.lastModified?.let { entry.setLastModifiedDate(Date(it)) }
                archive.putArchiveEntry(entry)
            }, archive::closeArchiveEntry)
        }
    }
}
