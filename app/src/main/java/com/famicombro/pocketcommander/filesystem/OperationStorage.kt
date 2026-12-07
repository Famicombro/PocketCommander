package com.famicombro.pocketcommander.filesystem

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Process
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.webkit.MimeTypeMap
import androidx.core.database.getLongOrNull
import androidx.core.net.toUri
import com.famicombro.pocketcommander.model.DocumentResource
import com.famicombro.pocketcommander.model.FileItem
import com.famicombro.pocketcommander.ui.BrowserLocation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.IOException
import java.nio.channels.Channels
import java.nio.file.Files
import java.nio.file.FileAlreadyExistsException
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.BasicFileAttributeView
import java.nio.file.attribute.FileTime

internal data class OperationSource(val parent: BrowserLocation, val item: FileItem)

internal fun validateOperationName(name: String) {
    if (name.isBlank() || name == "." || name == ".." || name.any { it == '/' || it == '\\' || it.isISOControl() }) {
        throw IOException("Недопустимое имя файла")
    }
}

internal class OperationStorage(private val context: Context) {
    private val shared = SharedStorageAccess(context)
    private val resolver = context.contentResolver

    fun source(source: OperationSource, requireUnchanged: Boolean = true): OperationNode {
        val expected = source.item
        val parent = directory(source.parent)
        val entries = if (parent is LocalOperationNode) listOf(parent.child(expected.name)) else parent.children()
        val node = entries.singleOrNull { node ->
            val matches = when (node) {
                is LocalOperationNode -> node.path == java.io.File(expected.resource.id).toPath().toAbsolutePath().normalize()
                is SafNode -> node.id == (expected.resource as? DocumentResource)?.documentId
                else -> false
            }
            matches && node.name == expected.name && node.isDirectory == expected.isDirectory
        } ?: throw IOException("Не удалось подтвердить имя, тип или идентификатор исходного объекта. Обновите список.")
        if (requireUnchanged) {
            val modified = when (node) {
                is LocalOperationNode -> node.listingModified
                is SafNode -> node.lastModified
                else -> null
            }
            if ((expected.size != null && node.size != expected.size) ||
                (expected.lastModified != null && modified != expected.lastModified)
            ) throw IOException("Размер или время изменения объекта отличается от показанного в списке. Обновите список.")
        }
        return node
    }

    fun directory(location: BrowserLocation): OperationNode {
        return when (location) {
            BrowserLocation.Volumes -> throw IOException("Выберите каталог назначения")
            is BrowserLocation.Private -> localDirectory(context.filesDir.toPath(), location.segments) {}
            is BrowserLocation.Shared -> localDirectory(
                location.volume.root.toPath(), location.segments,
                if (location.volume.primary) "primary" else location.volume.uuid
            ) { write ->
                shared.requireReadable(location.volume)
                if (write && (Environment.getExternalStorageState(location.volume.root) != Environment.MEDIA_MOUNTED ||
                        (Build.VERSION.SDK_INT < 30 && context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED))
                ) throw SecurityException("Накопитель доступен только для чтения или требуется разрешение на запись")
            }
            is BrowserLocation.Saf -> {
                val tree = location.treeUri.toUri()
                if (tree.scheme != "content" || !DocumentsContract.isTreeUri(tree) ||
                    DocumentsContract.getTreeDocumentId(tree) != location.rootId
                ) throw SecurityException("Некорректное дерево SAF")
                var node = SafNode(tree, location.rootId)
                for (folder in location.folders) {
                    node = node.children().filterIsInstance<SafNode>().singleOrNull { it.id == folder.id && it.isDirectory }
                        ?: throw IOException("Каталог SAF недоступен")
                }
                node.requireDirectory()
                node
            }
        }
    }

    /** Returns whether the target is the source's parent, including supported SAF aliases. */
    fun checkTransfer(source: OperationNode, target: OperationNode, destination: BrowserLocation): Boolean {
        return when {
            source is LocalOperationNode && target is LocalOperationNode -> {
                validateLocalTransfer(source.path, target.path)
                source.path.parent == target.path
            }
            source is SafNode && target is SafNode && source.tree == target.tree -> {
                val location = destination as BrowserLocation.Saf
                if (source.id == target.id || location.folders.any { it.id == source.id }) {
                    throw IOException("Нельзя копировать объект в свой подкаталог")
                }
                source.parentId == target.id
            }
            else -> {
                val origin = externalAddress(source)
                val directory = externalAddress(target)
                if (origin == null || directory == null) {
                    throw IOException("Не удалось подтвердить, что источник и назначение не пересекаются")
                }
                if (origin.volume == directory.volume && directory.parts.take(origin.parts.size) == origin.parts) {
                    throw IOException("Нельзя копировать объект в себя или свой подкаталог")
                }
                origin.volume == directory.volume && directory.parts == origin.parts.dropLast(1)
            }
        }
    }

    private data class ExternalAddress(val volume: String, val parts: List<String>)

    private fun externalAddress(node: OperationNode): ExternalAddress? {
        val volume: String
        val parts: List<String>
        when (node) {
            is LocalOperationNode -> {
                volume = node.volumeId ?: return null
                parts = node.segments
            }
            is SafNode -> {
                if (node.tree.authority != "com.android.externalstorage.documents" || ':' !in node.id) return null
                volume = node.id.substringBefore(':')
                parts = node.id.substringAfter(':').let { if (it.isEmpty()) emptyList() else it.split('/') }
            }
            else -> return null
        }
        if (volume.isEmpty() || parts.any { it.isEmpty() || it == "." || it == ".." || '\\' in it }) return null
        return ExternalAddress(volume.lowercase(), parts.map { it.lowercase() })
    }

    private fun localDirectory(
        root: Path,
        segments: List<String>,
        volumeId: String? = null,
        check: (Boolean) -> Unit
    ): LocalOperationNode {
        check(false)
        val base = root.toRealPath()
        val path = segments.fold(base) { parent, segment ->
            validateOperationName(segment)
            parent.resolve(segment)
        }
        return LocalOperationNode(base, path, check, volumeId).also {
            if (!it.isDirectory) throw IOException("Каталог недоступен")
        }
    }

    private data class SafMetadata(val name: String, val mime: String, val flags: Int, val size: Long?, val modified: Long?)

    private inner class SafNode(val tree: Uri, val id: String, val parentId: String? = null) : OperationNode {
        private val uri get() = DocumentsContract.buildDocumentUriUsingTree(tree, id)
        override val identity: Any get() = tree to id
        override val name get() = metadata().name
        override val isDirectory get() = metadata().mime == DocumentsContract.Document.MIME_TYPE_DIR
        override val creationTime: Long? get() = null
        override val size get() = metadata().size
        override val lastModified get() = metadata().modified

        private fun permission(write: Boolean) {
            val flag = if (write) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else Intent.FLAG_GRANT_READ_URI_PERMISSION
            if (context.checkUriPermission(tree, Process.myPid(), Process.myUid(), flag) != PackageManager.PERMISSION_GRANTED) {
                throw SecurityException("Нет разрешения SAF на ${if (write) "запись" else "чтение"}")
            }
        }

        private fun metadata(): SafMetadata {
            permission(false)
            val columns = arrayOf(
                Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_FLAGS,
                Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED
            )
            return resolver.query(uri, columns, null, null, null)?.use {
                if (!it.moveToFirst()) null else SafMetadata(
                    it.getString(0) ?: throw IOException("Имя документа недоступно"),
                    it.getString(1) ?: throw IOException("Тип документа недоступен"),
                    it.getInt(2), it.getLongOrNull(3)?.takeIf { value -> value >= 0 },
                    it.getLongOrNull(4)?.takeIf { value -> value > 0 }
                )
            } ?: throw IOException("Документ недоступен")
        }

        fun requireDirectory() {
            if (!isDirectory) throw IOException("Документ не является каталогом")
        }

        private fun childEntries(document: String, checkCancellation: () -> Unit = {}): Map<String, String> {
            permission(false)
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, document)
            val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME)
            return resolver.query(children, columns, null, null, null)?.use {
                val found = linkedMapOf<String, String>()
                while (it.moveToNext()) {
                    checkCancellation()
                    val child = it.getString(0) ?: throw IOException("Идентификатор документа недоступен")
                    if (child in found || child == document || child == DocumentsContract.getTreeDocumentId(tree)) {
                        throw IOException("Некорректная структура дерева SAF")
                    }
                    found[child] = it.getString(1) ?: throw IOException("Имя документа недоступно")
                }
                if (it.extras.getBoolean(DocumentsContract.EXTRA_LOADING, false)) throw IOException("Каталог ещё загружается")
                found
            } ?: throw IOException("Не удалось прочитать каталог SAF")
        }

        override fun children(): List<OperationNode> {
            requireDirectory()
            return childEntries(id).keys.map { child -> SafNode(tree, child, id) }
        }

        override suspend fun propertyChildren(onSkipped: () -> Unit): List<OperationNode> {
            val coroutine = currentCoroutineContext()
            return childEntries(id, coroutine::ensureActive).keys.map { child ->
                coroutine.ensureActive()
                SafNode(tree, child, id)
            }
        }

        private fun checkParent() {
            if (parentId != null && id !in childEntries(parentId)) throw IOException("Документ перемещён или удалён")
        }

        override fun openRead(): java.io.InputStream {
            permission(false)
            return resolver.openInputStream(uri) ?: throw IOException("Документ не читается")
        }

        override fun openWrite(): java.io.OutputStream {
            permission(true)
            checkParent()
            return resolver.openOutputStream(uri, "w") ?: throw IOException("Запись документа недоступна")
        }

        override fun create(name: String, directory: Boolean): OperationNode {
            validateOperationName(name)
            permission(true)
            checkParent()
            if (metadata().flags and DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE == 0) {
                throw IOException("Провайдер SAF запрещает создание")
            }
            val before = childEntries(id)
            if (name in before.values) throw FileAlreadyExistsException(name)
            val mime = if (directory) DocumentsContract.Document.MIME_TYPE_DIR
            else MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
                ?: "application/octet-stream"
            val created = DocumentsContract.createDocument(resolver, uri, mime, name)
                ?: throw IOException("Не удалось создать документ")
            val childId = DocumentsContract.getDocumentId(created)
            if (created.authority != tree.authority || childId == id || childId in before) {
                throw IOException("Провайдер вернул существующий или посторонний документ")
            }
            val after = childEntries(id)
            if (childId !in after) throw IOException("Созданный документ не найден в каталоге")
            val child = SafNode(tree, childId, id)
            val nameChanged = after[childId] != name
            val occupied = after.any { (otherId, otherName) ->
                otherId != childId && otherName.equals(name, ignoreCase = nameChanged)
            }
            if (occupied || nameChanged || child.isDirectory != directory) {
                child.deleteEmpty()
                if (occupied) throw FileAlreadyExistsException(name)
                throw IOException("Провайдер изменил имя или тип создаваемого документа")
            }
            return child
        }

        override fun checkDeletion() {
            permission(true)
            checkParent()
            if (id == DocumentsContract.getTreeDocumentId(tree)) throw SecurityException("Корень SAF защищён")
            if (metadata().flags and DocumentsContract.Document.FLAG_SUPPORTS_DELETE == 0) {
                throw IOException("Провайдер SAF запрещает удаление")
            }
        }

        override fun deleteEmpty() {
            checkDeletion()
            if (isDirectory && children().isNotEmpty()) {
                throw IOException("Каталог изменился и не пуст")
            }
            if (!DocumentsContract.deleteDocument(resolver, uri)) throw IOException("Документ не удалён")
        }
    }
}

internal fun validateLocalTransfer(source: Path, destination: Path) {
    if (destination.startsWith(source)) {
        throw IOException("Нельзя копировать объект в себя или свой подкаталог")
    }
}

internal class LocalOperationNode(
    private val root: Path,
    val path: Path,
    private val access: (Boolean) -> Unit = {},
    val volumeId: String? = null
) : OperationNode {
    val segments: List<String> get() = if (path == root) emptyList() else root.relativize(path).map { it.toString() }
    override val name: String get() = path.fileName.toString()
    private val key = attributes(false).fileKey()
    override val identity: Any get() = path
    override val isDirectory get() = checked(false).isDirectory
    override val creationTime get() = checked(false).let { attrs ->
        // Android's Unix attributes fall back to mtime when birth time is unavailable.
        attrs.creationTime().takeIf { it.toMillis() > 0 && it != attrs.lastModifiedTime() }?.toMillis()
    }
    override val size get() = checked(false).takeIf { it.isRegularFile }?.size()
    override val lastModified get() = checked(false).lastModifiedTime().toMillis().takeIf { it > 0 }
    val listingModified get(): Long? {
        checked(false)
        // Match the source listing, which uses File.lastModified rather than NIO timestamps.
        return path.toFile().lastModified().takeIf { it > 0 }
    }

    private fun attributes(write: Boolean): BasicFileAttributes {
        access(write)
        if (!path.startsWith(root) || root.toRealPath() != root) throw SecurityException("Путь вне разрешённого корня")
        var parent = root
        for (segment in root.relativize(path)) {
            parent = parent.resolve(segment)
            if (Files.isSymbolicLink(parent)) throw SecurityException("Символические ссылки не поддерживаются")
        }
        return Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS).also {
            if (!it.isDirectory && !it.isRegularFile) throw IOException("Неподдерживаемый тип объекта")
        }
    }

    private fun checked(write: Boolean): BasicFileAttributes = attributes(write).also {
        if (key != null && it.fileKey() != key) throw IOException("Объект был заменён")
    }

    override fun children(): List<OperationNode> = listChildren(onSkipped = null)

    override suspend fun propertyChildren(onSkipped: () -> Unit): List<OperationNode> {
        val coroutine = currentCoroutineContext()
        return listChildren(onSkipped, coroutine::ensureActive)
    }

    private fun listChildren(onSkipped: (() -> Unit)?, checkCancellation: () -> Unit = {}): List<OperationNode> {
        if (!isDirectory) throw IOException("Объект не является каталогом")
        return Files.newDirectoryStream(path).use { entries ->
            entries.mapNotNull { child ->
                checkCancellation()
                try {
                    LocalOperationNode(root, child, access, volumeId)
                } catch (error: IOException) {
                    if (onSkipped == null) throw error
                    onSkipped()
                    null
                } catch (error: SecurityException) {
                    if (onSkipped == null) throw error
                    onSkipped()
                    null
                }
            }
        }
    }

    override fun setLastModified(value: Long): Boolean {
        checked(true)
        val view = Files.getFileAttributeView(path, BasicFileAttributeView::class.java, NOFOLLOW_LINKS) ?: return false
        view.setTimes(FileTime.fromMillis(value), null, null)
        return true
    }

    fun child(name: String): LocalOperationNode {
        validateOperationName(name)
        checked(false)
        return LocalOperationNode(root, path.resolve(name), access, volumeId)
    }

    override fun openRead(): java.io.InputStream {
        checked(false)
        return Channels.newInputStream(Files.newByteChannel(path, StandardOpenOption.READ, NOFOLLOW_LINKS))
    }

    override fun openWrite(): java.io.OutputStream {
        checked(true)
        return Channels.newOutputStream(Files.newByteChannel(path, StandardOpenOption.WRITE, NOFOLLOW_LINKS))
    }

    override fun create(name: String, directory: Boolean): OperationNode {
        validateOperationName(name)
        checked(true)
        val child = path.resolve(name)
        if (directory) Files.createDirectory(child) else Files.createFile(child)
        return LocalOperationNode(root, child, access, volumeId)
    }

    override fun checkDeletion() {
        checked(true)
        if (path == root) throw SecurityException("Корень накопителя защищён")
        if (!Files.isWritable(path.parent)) throw SecurityException("Нет разрешения на изменение каталога")
    }

    override fun deleteEmpty() {
        checkDeletion()
        Files.delete(path)
    }
}
