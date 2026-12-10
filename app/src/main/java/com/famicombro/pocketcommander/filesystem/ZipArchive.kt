package com.famicombro.pocketcommander.filesystem

import com.famicombro.pocketcommander.model.FileItem
import com.famicombro.pocketcommander.model.LocalResource
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.FilterInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

internal interface ArchiveFormat {
    val extension: String
    suspend fun <T> read(file: File, use: suspend (ArchiveEntry, (ArchiveEntry, String) -> OperationNode) -> T): T
    suspend fun write(output: OutputStream, sources: List<OperationNode>, observer: OperationObserver? = null, onBytes: (Int) -> Unit)
}

internal fun FileItem.isZip(): Boolean = !isDirectory && name.endsWith(".${ZipArchive.extension}", ignoreCase = true)

internal object ZipArchive : ArchiveFormat {
    override val extension = "zip"

    override suspend fun <T> read(file: File, use: suspend (ArchiveEntry, (ArchiveEntry, String) -> OperationNode) -> T): T =
        ZipFile(file).use { zip ->
            val records = mutableMapOf<ArchiveEntry, ZipEntry>()
            use(index(zip, records)) { entry, name -> ArchiveReadNode(zip, entry, name, records) }
        }

    private suspend fun index(file: ZipFile, records: MutableMap<ArchiveEntry, ZipEntry>): ArchiveEntry {
        val root = ArchiveEntry(emptyList(), true)
        val entries = file.entries()
        var count = 0
        var nodes = 0
        var pathCharacters = 0L
        var files = 0L
        var bytes: Long? = 0
        while (entries.hasMoreElements()) {
            currentCoroutineContext().ensureActive()
            val entry = entries.nextElement()
            pathCharacters += entry.name.length
            if (++count > 100_000 || pathCharacters > 8_000_000L) throw IOException("Слишком много записей в ZIP")
            val path = checkedZipPath(entry.name)
            if (entry.method != ZipEntry.STORED && entry.method != ZipEntry.DEFLATED) {
                throw IOException("Неподдерживаемый метод сжатия ZIP")
            }
            var parent = root
            for ((index, name) in path.withIndex()) {
                val leaf = index == path.lastIndex
                val directory = !leaf || entry.isDirectory
                val child = parent.children.getOrPut(name) {
                    if (++nodes > 100_000) throw IOException("Слишком много путей в ZIP")
                    ArchiveEntry(path.take(index + 1), directory)
                }
                if (child.directory != directory || (leaf && child in records)) {
                    throw IOException("Повторяющийся или несовместимый путь в ZIP")
                }
                if (leaf) {
                    records[child] = entry
                    child.size = entry.size.takeIf { !directory && it >= 0 }
                    child.modified = entry.time.takeIf { it > 0 }
                    if (!directory) {
                        files++
                        val size = child.size
                        bytes = bytes?.takeIf { size != null && it <= Long.MAX_VALUE - size }?.plus(size ?: 0)
                    }
                }
                parent = child
            }
        }
        root.fileCount = files
        root.totalBytes = bytes
        return root
    }

    suspend fun verify(file: File) = read(file) { root, node ->
        val buffer = ByteArray(64 * 1024)
        suspend fun verifyEntry(entry: ArchiveEntry) {
            currentCoroutineContext().ensureActive()
            if (entry.directory) entry.children.values.forEach { verifyEntry(it) }
            else node(entry, entry.path.last()).openRead().use { input ->
                do {
                    currentCoroutineContext().ensureActive()
                } while (input.read(buffer) >= 0)
            }
        }
        verifyEntry(root)
    }

    override suspend fun write(output: OutputStream, sources: List<OperationNode>, observer: OperationObserver?, onBytes: (Int) -> Unit) {
        ZipOutputStream(output.buffered()).use { zip ->
            val buffer = ByteArray(64 * 1024)
            suspend fun add(node: OperationNode, prefix: String, parents: Set<Any>) {
                currentCoroutineContext().ensureActive()
                if (node.identity in parents || parents.size >= 128) throw IOException("Цикл или слишком глубокий каталог")
                validateOperationName(node.name)
                val name = prefix + node.name + if (node.isDirectory) "/" else ""
                checkedZipPath(name)
                val entry = ZipEntry(name)
                node.lastModified?.let { entry.time = it }
                zip.putNextEntry(entry)
                if (!node.isDirectory) {
                    observer?.fileStarted(node.name)
                    node.openRead().use { input ->
                        copyArchiveBytes(input, zip, buffer) { count ->
                            onBytes(count)
                            observer?.bytesProcessed(count.toLong())
                        }
                    }
                }
                zip.closeEntry()
                if (!node.isDirectory) observer?.fileProcessed()
                if (node.isDirectory) node.children().forEach { add(it, name, parents + node.identity) }
            }
            sources.forEach { add(it, "", emptySet()) }
        }
    }
}

internal class ArchiveEntry(val path: List<String>, val directory: Boolean) {
    var fileCount: Long? = null
    var totalBytes: Long? = null
    var size: Long? = null
    var modified: Long? = null
    val children = linkedMapOf<String, ArchiveEntry>()

    fun at(segments: List<String>): ArchiveEntry = segments.fold(this) { parent, name ->
        parent.children[name] ?: throw IOException("Запись ZIP не найдена")
    }

    fun item(): FileItem {
        val name = path.last()
        return FileItem(LocalResource(path.joinToString("/"), name, directory, null, size, modified))
    }
}

internal class ArchiveReadNode(
    private val zip: ZipFile, private val record: ArchiveEntry, override val name: String,
    private val records: Map<ArchiveEntry, ZipEntry>
) : OperationNode {
    override val isDirectory get() = record.directory
    override val identity: Any get() = record
    override val creationTime: Long? get() = null
    override val lastModified get() = record.modified
    override val size get() = record.size
    override fun children(): List<OperationNode> = record.children.map { (name, entry) -> ArchiveReadNode(zip, entry, name, records) }
    override fun openRead(): InputStream {
        val entry = records[record]?.takeUnless { isDirectory } ?: throw IOException("Файл ZIP недоступен")
        val stream = zip.getInputStream(entry) ?: throw IOException("Файл ZIP недоступен")
        return CheckedZipInput(stream, entry)
    }
    override fun openWrite(): OutputStream = readOnly()
    override fun create(name: String, directory: Boolean): OperationNode = readOnly()
    override fun checkDeletion(): Unit = readOnly()
    override fun deleteEmpty(): Unit = readOnly()
    private fun readOnly(): Nothing = throw IOException("ZIP открыт только для чтения")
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
        if (bytes > entry.size) throw IOException("Неверный размер записи ZIP")
    }

    private fun verify() {
        if (entry.size != bytes || entry.crc != crc.value) throw IOException("Ошибка контрольной суммы ZIP")
    }
}

internal fun checkedZipPath(raw: String): List<String> {
    val path = raw.removeSuffix("/").split('/')
    if (path.size > 128 || raw.startsWith('/') || path.first().let { it.length >= 2 && it[1] == ':' }) {
        throw IOException("Небезопасный путь в ZIP")
    }
    for (segment in path) {
        if (segment.isBlank() || segment == "." || segment == ".." ||
            segment.any { it == '\\' || it == ':' || it.isISOControl() }
        ) throw IOException("Небезопасный путь в ZIP")
    }
    return path
}

internal suspend fun copyArchiveBytes(
    input: InputStream, output: OutputStream, buffer: ByteArray = ByteArray(64 * 1024), onBytes: (Int) -> Unit = {}
) {
    while (true) {
        currentCoroutineContext().ensureActive()
        val count = input.read(buffer)
        if (count < 0) return
        output.write(buffer, 0, count)
        onBytes(count)
    }
}
