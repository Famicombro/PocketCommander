package com.famicombro.pocketcommander.filesystem

import com.famicombro.pocketcommander.R.string as Msg
import com.famicombro.pocketcommander.appText

import com.famicombro.pocketcommander.model.FileItem
import com.famicombro.pocketcommander.model.LocalResource
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.FilterInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.file.Files
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

internal interface ArchiveFormat {
    val extension: String
    suspend fun <T> read(file: File, use: suspend (ArchiveEntry, (ArchiveEntry, String) -> OperationNode) -> T): T
    suspend fun create(file: File, sources: List<OperationNode>, observer: OperationObserver?, level: Compression)
}

internal enum class Compression(val zipLevel: Int) { NONE(0), FAST(1), NORMAL(-1), MAXIMUM(9) }

internal fun archiveFormat(name: String): ArchiveFormat? = when (name.substringAfterLast('.', "").lowercase()) {
    "zip" -> ZipArchive
    "7z" -> SevenZipArchive
    "rar" -> RarArchive
    else -> null
}

internal fun FileItem.isSupportedArchive(): Boolean = !isDirectory && archiveFormat(name) != null

internal object ZipArchive : ArchiveFormat {
    override val extension = "zip"

    override suspend fun <T> read(file: File, use: suspend (ArchiveEntry, (ArchiveEntry, String) -> OperationNode) -> T): T =
        readSnapshot(file, false, use)

    suspend fun <T> withPrivateSnapshot(
        cache: File, openSource: () -> InputStream, onBytes: (Int) -> Unit = {}, onCleanup: () -> Unit = {}, format: ArchiveFormat = ZipArchive,
        use: suspend (ArchiveEntry, (ArchiveEntry, String) -> OperationNode) -> T
    ): T {
        val staged = Files.createTempFile(cache.toPath(), "archive-", ".${format.extension}").toFile()
        var readOnly = false
        var failed: Exception? = null
        try {
            openSource().use { input ->
                staged.outputStream().buffered().use { output -> copyArchiveBytes(input, output, onBytes = onBytes) }
            }
            // The fresh file is owned by this scope. No path or writable handle is exposed to its readers.
            readOnly = staged.setReadOnly()
            return if (format === ZipArchive) readSnapshot(staged, readOnly, use) else format.read(staged, use)
        } catch (error: Exception) {
            failed = error
            throw error
        } finally {
            onCleanup()
            try {
                if (readOnly) staged.setWritable(true)
                Files.deleteIfExists(staged.toPath())
            } catch (cleanup: IOException) {
                if (failed == null) throw cleanup
                failed.addSuppressed(cleanup)
            }
        }
    }

    private suspend fun <T> readSnapshot(
        file: File, immutableSnapshot: Boolean, use: suspend (ArchiveEntry, (ArchiveEntry, String) -> OperationNode) -> T
    ): T {
        val indexed = try {
            openIndex(file, Charsets.UTF_8)
        } catch (_: ZipNameDecodingException) {
            currentCoroutineContext().ensureActive()
            // ZipFile still uses UTF-8 for entries with the language encoding bit set.
            openIndex(file, Charset.forName("IBM866"))
        }
        return indexed.zip.use { zip ->
            use(indexed.root) { entry, name -> ArchiveReadNode(entry, name, immutableSnapshot) { record ->
                val item = indexed.records[record] ?: throw IOException(appText(Msg.pc_zip_file_unavailable))
                CheckedZipInput(zip.getInputStream(item) ?: throw IOException(appText(Msg.pc_zip_file_unavailable)), item)
            } }
        }
    }

    private class ZipNameDecodingException(cause: Exception) : ZipException(cause.message) {
        init { initCause(cause) }
    }

    private data class IndexedZip(val zip: ZipFile, val root: ArchiveEntry, val records: Map<ArchiveEntry, ZipEntry>)

    private suspend fun openIndex(file: File, charset: Charset): IndexedZip {
        val zip = try {
            ZipFile(file, charset)
        } catch (error: ZipException) {
            // Android and OpenJDK can validate names when opening the central directory.
            if (error.cause is CharacterCodingException ||
                error.message == "invalid CEN header (bad entry name)" ||
                error.message == "invalid CEN header (bad entry name or comment)" ||
                error.message == "invalid CEN header (invalid entry name)"
            ) throw ZipNameDecodingException(error)
            throw error
        }
        try {
            val records = mutableMapOf<ArchiveEntry, ZipEntry>()
            return IndexedZip(zip, index(zip, records), records)
        } catch (error: Throwable) {
            try {
                zip.close()
            } catch (closeError: IOException) {
                error.addSuppressed(closeError)
            }
            throw error
        }
    }

    private suspend fun index(file: ZipFile, records: MutableMap<ArchiveEntry, ZipEntry>): ArchiveEntry {
        val index = ArchiveIndex(records)
        val entries = file.entries()
        while (entries.hasMoreElements()) {
            currentCoroutineContext().ensureActive()
            val entry = try {
                entries.nextElement()
            } catch (error: IllegalArgumentException) {
                // Older runtimes can defer decoding until enumeration.
                val message = error.message.orEmpty()
                if (error.cause is CharacterCodingException ||
                    message.startsWith("MALFORMED") || message.startsWith("UNMAPPABLE")
                ) throw ZipNameDecodingException(error)
                throw error
            }
            if (entry.method != ZipEntry.STORED && entry.method != ZipEntry.DEFLATED) {
                throw IOException(appText(Msg.pc_unsupported_zip_compression_method))
            }
            index.add(entry.name, entry.isDirectory, entry.size.takeIf { it >= 0 }, entry.time, entry)
        }
        return index.root
    }

    class ArchiveIndex<T>(private val records: MutableMap<ArchiveEntry, T>) {
        val root = ArchiveEntry(emptyList(), true)
        private var count = 0
        private var nodes = 0
        private var pathCharacters = 0L

        fun add(raw: String, isDirectory: Boolean, size: Long?, modified: Long, entry: T) {
            pathCharacters += raw.length
            if (++count > 100_000 || pathCharacters > 8_000_000L) throw IOException(appText(Msg.pc_too_many_zip_entries))
            val path = checkedZipPath(raw)

            var parent = root
            for ((index, name) in path.withIndex()) {
                if (!isDirectory) {
                    parent.countFile(size)
                    parent.firstStream = minOf(parent.firstStream, count)
                }
                val leaf = index == path.lastIndex
                val directory = !leaf || isDirectory
                val child = parent.children.getOrPut(name) {
                    if (++nodes > 100_000) throw IOException(appText(Msg.pc_too_many_zip_paths))
                    ArchiveEntry(path.take(index + 1), directory)
                }
                if (child.directory != directory || (leaf && child in records)) {
                    throw IOException(appText(Msg.pc_duplicate_or_conflicting_zip_path))
                }
                if (leaf) {
                    if (!directory) child.firstStream = count
                    records[child] = entry
                    child.size = size.takeUnless { directory }
                    child.modified = modified.takeIf { it > 0 }
                }
                parent = child
            }
        }
    }

    suspend fun verify(file: File, observer: OperationObserver? = null, format: ArchiveFormat = ZipArchive) = format.read(file) { root, node ->
        observer?.discoveredTotals(root.fileCount, root.totalBytes)
        val buffer = ByteArray(64 * 1024)
        suspend fun verifyEntry(entry: ArchiveEntry) {
            currentCoroutineContext().ensureActive()
            if (entry.directory) entry.children.values.forEach { verifyEntry(it) }
            else node(entry, entry.path.last()).openRead().use { input ->
                observer?.fileStarted(entry.path.last())
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    observer?.bytesProcessed(count.toLong())
                }
                observer?.fileProcessed()
            }
        }
        verifyEntry(root)
    }

    override suspend fun create(file: File, sources: List<OperationNode>, observer: OperationObserver?, level: Compression) =
        write(file.outputStream(), sources, observer, level) {}

    suspend fun write(output: OutputStream, sources: List<OperationNode>, observer: OperationObserver? = null,
                      level: Compression = Compression.NORMAL, onBytes: (Int) -> Unit) {
        ZipOutputStream(output.buffered(), Charsets.UTF_8).use { zip ->
            zip.setLevel(level.zipLevel)
            writeEntries(sources, observer, zip, onBytes, { node, name ->
                val entry = ZipEntry(name)
                node.lastModified?.let { entry.time = it }
                zip.putNextEntry(entry)
            }, zip::closeEntry)
        }
    }

    suspend fun writeEntries(
        sources: List<OperationNode>, observer: OperationObserver?, output: OutputStream, onBytes: (Int) -> Unit,
        begin: (OperationNode, String) -> Unit, end: () -> Unit
    ) {
        val buffer = ByteArray(64 * 1024)
        suspend fun add(node: OperationNode, prefix: String, parents: Set<Any>) {
            currentCoroutineContext().ensureActive()
            if (node.identity in parents || parents.size >= 128) throw IOException(appText(Msg.pc_cycle_or_excessive_folder_depth))
            validateOperationName(node.name)
            val name = prefix + node.name + if (node.isDirectory) "/" else ""
            checkedZipPath(name)
            begin(node, name)
            if (!node.isDirectory) {
                observer?.fileStarted(node.name)
                val expected = node.size
                node.openRead().use { input ->
                    copyArchiveBytes(input, output, buffer, expected) { count ->
                        onBytes(count)
                        observer?.bytesProcessed(count.toLong())
                    }
                }
            }
            end()
            if (!node.isDirectory) observer?.fileProcessed()
            if (node.isDirectory) node.children().forEach { add(it, name, parents + node.identity) }
        }
        sources.forEach { add(it, "", emptySet()) }
    }
}

internal class ArchiveEntry(val path: List<String>, val directory: Boolean) {
    private var descendantCount = 0L
    private var descendantBytes: Long? = 0
    val fileCount: Long get() = if (directory) descendantCount else 1
    val totalBytes: Long? get() = if (directory) descendantBytes else size
    var size: Long? = null
    var firstStream: Int = Int.MAX_VALUE
    var modified: Long? = null
    val children = linkedMapOf<String, ArchiveEntry>()

    fun countFile(size: Long?) {
        descendantCount++
        descendantBytes = descendantBytes?.takeIf { size != null && it <= Long.MAX_VALUE - size }?.plus(size ?: 0)
    }

    fun at(segments: List<String>): ArchiveEntry = segments.fold(this) { parent, name ->
        parent.children[name] ?: throw IOException(appText(Msg.pc_zip_entry_not_found))
    }

    fun item(): FileItem {
        val name = path.last()
        return FileItem(LocalResource(path.joinToString("/"), name, directory, null, size, modified))
    }
}

internal fun OperationNode.hasImmutableZipSnapshot(): Boolean =
    (this as? ArchiveReadNode)?.immutableSnapshot == true

internal class ArchiveReadNode(
    private val record: ArchiveEntry, override val name: String,
    val immutableSnapshot: Boolean, private val open: (ArchiveEntry) -> InputStream
) : OperationNode {
    override val isDirectory get() = record.directory
    override val identity: Any get() = record
    override val address get() = ObjectAddress(isolatedArchiveSource = true)
    override val creationTime: Long? get() = null
    override val lastModified get() = record.modified
    override val size get() = record.size
    override fun children(): List<OperationNode> = record.children.map { (name, entry) ->
        ArchiveReadNode(entry, name, immutableSnapshot, open)
    }
    override fun openRead(): InputStream =
        if (isDirectory) throw IOException(appText(Msg.pc_zip_file_unavailable)) else open(record)
    override fun openWrite(): OutputStream = readOnly()
    override fun create(name: String, directory: Boolean): OperationNode = readOnly()
    override fun checkDeletion(): Unit = readOnly()
    override fun deleteEmpty(): Unit = readOnly()
    private fun readOnly(): Nothing = throw IOException(appText(Msg.pc_zip_archive_is_read_only))
}

private class CheckedZipInput(stream: InputStream, private val entry: ZipEntry) : FilterInputStream(stream) {
    private val crc = CRC32()
    private var bytes = 0L

    override fun read(): Int {
        val value = super.read()
        if (value < 0) verify() else { crc.update(value); addBytes(1) }
        return value
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val count = super.read(buffer, offset, length)
        if (count < 0) verify() else { crc.update(buffer, offset, count); addBytes(count) }
        return count
    }

    private fun addBytes(count: Int) {
        bytes += count
        if (bytes > entry.size) throw IOException(appText(Msg.pc_invalid_zip_entry_size))
    }

    private fun verify() {
        if (entry.size != bytes || entry.crc != crc.value) throw IOException(appText(Msg.pc_zip_checksum_error))
    }
}

internal fun checkedZipPath(raw: String): List<String> {
    val path = raw.removeSuffix("/").split('/')
    if (path.size > 128 || raw.startsWith('/') || path.first().let { it.length >= 2 && it[1] == ':' }) {
        throw IOException(appText(Msg.pc_unsafe_zip_path))
    }
    for (segment in path) {
        if (segment.isBlank() || segment == "." || segment == ".." ||
            segment.any { it == '\\' || it == ':' || it.isISOControl() }
        ) throw IOException(appText(Msg.pc_unsafe_zip_path))
    }
    return path
}

internal suspend fun copyArchiveBytes(
    input: InputStream, output: OutputStream, buffer: ByteArray = ByteArray(64 * 1024),
    expected: Long? = null, onBytes: (Int) -> Unit = {}
) {
    val context = currentCoroutineContext()
    var copied = 0L
    while (true) {
        context.ensureActive()
        val count = input.read(buffer)
        context.ensureActive()
        if (count < 0) {
            if (expected != null && copied != expected) throw IOException(appText(Msg.pc_archive_source_size_mismatch))
            return
        }
        copied += count
        if (expected != null && copied > expected) throw IOException(appText(Msg.pc_archive_source_size_mismatch))
        output.write(buffer, 0, count)
        onBytes(count)
    }
}
