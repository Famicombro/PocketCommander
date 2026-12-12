package com.famicombro.pocketcommander.filesystem

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Process
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.webkit.MimeTypeMap
import android.system.Os
import android.system.OsConstants
import androidx.core.database.getLongOrNull
import androidx.core.net.toUri
import com.famicombro.pocketcommander.model.DocumentResource
import com.famicombro.pocketcommander.model.FileItem
import com.famicombro.pocketcommander.ui.BrowserLocation
import com.famicombro.pocketcommander.ui.SafFolder
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import java.io.IOException
import java.nio.channels.Channels
import java.nio.file.Files
import java.nio.file.FileAlreadyExistsException
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.BasicFileAttributeView
import java.nio.file.attribute.FileTime
import java.util.UUID
import java.util.zip.ZipException

internal data class OperationSource(val parent: BrowserLocation, val item: FileItem)

internal data class NameChange(val id: String, val name: String, val documentId: String? = null)

internal fun validateOperationName(name: String) {
    if (name.isBlank() || name == "." || name == ".." || name.any { it == '/' || it == '\\' || it.isISOControl() }) {
        throw IOException("Недопустимое имя файла")
    }
}

internal class OperationStorage(private val context: Context) {
    private val shared = SharedStorageAccess(context)
    private val resolver = context.contentResolver
    private val archiveIndexes = linkedMapOf<OperationSource, ArchiveEntry>()

    suspend fun listArchive(location: BrowserLocation.Archive): Result<List<FileItem>> = withContext(Dispatchers.IO) {
        try {
            source(location.source)
            val cached = synchronized(archiveIndexes) { archiveIndexes[location.source] }
            val index = cached ?: withArchive(location.source) { root, _ ->
                synchronized(archiveIndexes) {
                    if (archiveIndexes.size >= 2) archiveIndexes.remove(archiveIndexes.keys.first())
                    archiveIndexes[location.source] = root
                }
                root
            }
            Result.success(index.at(location.segments).children.values.map { it.item() })
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Result.failure(error)
        }
    }

    suspend fun <T> withArchive(
        archive: OperationSource, onBytes: (Int) -> Unit = {}, onCleanup: () -> Unit = {},
        use: suspend (ArchiveEntry, (ArchiveEntry, String) -> OperationNode) -> T
    ): T {
        val source = source(archive)
        try {
            return ZipArchive.withPrivateSnapshot(context.cacheDir, source::openRead, onBytes, onCleanup, use)
        } catch (error: ZipException) {
            throw IOException("ZIP повреждён или использует неподдерживаемый вариант сжатия.", error)
        }
    }

    suspend fun <T> withNewZip(
        name: String, sources: List<OperationNode>, observer: OperationObserver, onVerify: () -> Unit,
        use: suspend (OperationNode) -> T
    ): T {
        validateOperationName(name)
        checkedZipPath(name)
        val root = Files.createTempDirectory(context.cacheDir.toPath(), "new-zip-").toRealPath()
        val file = root.resolve(name)
        var failed: Exception? = null
        try {
            ZipArchive.write(Files.newOutputStream(file), sources, observer) {}
            onVerify()
            ZipArchive.verify(file.toFile())
            return use(LocalOperationNode(root, file))
        } catch (error: Exception) {
            failed = error
            throw error
        } finally {
            observer.cleanupStarted()
            try {
                Files.deleteIfExists(file)
                Files.deleteIfExists(root)
            } catch (cleanup: IOException) {
                if (failed == null) throw cleanup
                failed.addSuppressed(cleanup)
            }
        }
    }

    fun createFolder(location: BrowserLocation, name: String): NameChange =
        directory(location).create(name, directory = true).asNameChange()

    suspend fun rename(source: OperationSource, name: String): NameChange {
        validateOperationName(name)
        val node = source(source)
        val parent = directory(source.parent)
        if (node.name == name) return node.asNameChange()
        val caseOnly = node.name.equals(name, ignoreCase = true) &&
            (parent !is LocalOperationNode || Files.exists(parent.path.resolve(name), NOFOLLOW_LINKS))
        if (caseOnly && parent.children().any { it.name == name }) throw FileAlreadyExistsException(name)
        val engine = FileOperations()
        var result: OperationNode = node
        if (caseOnly) {
            val temporaryName = "PocketCommander-${UUID.randomUUID()}"
            engine.copy(node, parent, move = true, targetName = temporaryName, onCompleted = { result = it })
            try {
                engine.copy(result, parent, move = true, targetName = name, onCompleted = { result = it })
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                throw IOException("Не удалось завершить смену регистра. Проверьте копию $temporaryName. ${error.message.orEmpty()}", error)
            }
        } else {
            engine.copy(node, parent, move = true, targetName = name, onCompleted = { result = it })
        }
        return result.asNameChange()
    }

    fun relocatedDirectory(location: BrowserLocation, source: OperationSource, result: NameChange): BrowserLocation? {
        if (!source.item.isDirectory) return null
        val oldRoot = source.parent.child(source.item) ?: return null
        fun newSegments(before: List<String>, current: List<String>): List<String>? =
            if (current.take(before.size) == before) before.dropLast(1) + result.name + current.drop(before.size)
            else null

        return when {
            oldRoot is BrowserLocation.Private && location is BrowserLocation.Private ->
                newSegments(oldRoot.segments, location.segments)?.let { location.copy(segments = it) }
            oldRoot is BrowserLocation.Shared && location is BrowserLocation.Shared &&
                oldRoot.volume.matches(location.volume) ->
                newSegments(oldRoot.segments, location.segments)?.let { location.copy(segments = it) }
            location is BrowserLocation.Saf -> {
                val index = if (oldRoot is BrowserLocation.Saf && oldRoot.treeUri == location.treeUri) {
                    if (location.folders.take(oldRoot.folders.size).map { it.id } != oldRoot.folders.map { it.id }) return null
                    oldRoot.folders.lastIndex
                } else {
                    val address = externalLocation(oldRoot) ?: return null
                    location.folders.indexOfFirst { safAddress(location.treeUri.toUri(), it.id) == address }
                }
                // A separately granted root cannot be retargeted to a new document ID automatically.
                if (index < 0) return null
                var renamed = location.copy(folders = location.folders.take(index))
                for (name in listOf(result.name) + location.folders.drop(index + 1).map { it.name }) {
                    val child = directory(renamed).children().filterIsInstance<SafNode>()
                        .singleOrNull { it.isDirectory && it.name == name } ?: break
                    renamed = renamed.copy(folders = renamed.folders + SafFolder(child.id, child.name))
                }
                renamed
            }
            location is BrowserLocation.Shared && oldRoot is BrowserLocation.Saf -> {
                // Match known volume/document identity against the direct panel's existing segments.
                val origin = externalLocation(oldRoot) ?: return null
                val target = externalLocation(location)
                val depth = origin.parts.size
                if (depth == 0 || target == null || target.volume != origin.volume ||
                    target.parts.take(depth) != origin.parts
                ) return null
                location.copy(segments = location.segments.take(depth - 1) + result.name + location.segments.drop(depth))
            }
            else -> null
        }
    }

    fun openTarget(source: OperationSource, forInstallation: Boolean = false): OpenTarget {
        require(!forInstallation || source.item.isApkFile())
        val node = source(source, requireUnchanged = forInstallation)
        if (node.isDirectory) throw IOException("Выберите файл.")
        val mime = if (forInstallation) APK_MIME_TYPE else when (node) {
            is SafNode -> node.mime
            else -> null
        }?.takeUnless { it.isBlank() || it == "application/octet-stream" }
            ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(node.name.substringAfterLast('.', "").lowercase())
            ?: "application/octet-stream"
        val uri = when (node) {
            is SafNode -> node.readUri()
            is LocalOperationNode -> OpenFileProvider.register(context, node, mime)
            else -> error("Unsupported storage")
        }
        return OpenTarget(uri, mime)
    }

    private fun OperationNode.asNameChange(): NameChange = when (this) {
        is LocalOperationNode -> NameChange(path.toString(), name)
        is SafNode -> NameChange(uri.toString(), name, id)
        else -> error("Unsupported storage")
    }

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

    internal fun canCreateIn(location: BrowserLocation): Boolean = when (val node = directory(location)) {
        is LocalOperationNode -> node.canCreateChildren()
        is SafNode -> node.canCreateChildren()
        else -> false
    }

    internal suspend fun canRemoveSources(sources: List<OperationSource>): Boolean {
        if (sources.isEmpty()) return false
        val coroutine = currentCoroutineContext()
        return sources.groupBy { it.parent }.all { (location, group) ->
            coroutine.ensureActive()
            when (val parent = directory(location)) {
                is LocalOperationNode -> group.all {
                    coroutine.ensureActive()
                    val child = parent.child(it.item.name)
                    child.path.toString() == it.item.resource.id && child.canRemove()
                }
                is SafNode -> parent.canRemoveChildren(group, coroutine::ensureActive)
                else -> false
            }
        }
    }

    fun directory(location: BrowserLocation): OperationNode {
        return when (location) {
            BrowserLocation.Home, BrowserLocation.Volumes -> throw IOException("Выберите каталог назначения")
            is BrowserLocation.Archive -> throw IOException("Архив открыт только для чтения")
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

    fun transferIdentity(node: OperationNode): Any =
        externalAddress(node) ?: if (node is SafNode) node.tree.authority to node.id else node.identity

    private data class ExternalAddress(val volume: String, val parts: List<String>)

    private fun externalLocation(location: BrowserLocation): ExternalAddress? = when (location) {
        is BrowserLocation.Shared -> {
            val volume = if (location.volume.primary) "primary" else location.volume.uuid
            volume?.let { ExternalAddress(it.lowercase(), location.segments.map(String::lowercase)) }
        }
        is BrowserLocation.Saf -> safAddress(location.treeUri.toUri(), location.documentId)
        else -> null
    }

    private fun safAddress(tree: Uri, id: String): ExternalAddress? {
        if (tree.authority != "com.android.externalstorage.documents" || ':' !in id) return null
        val volume = id.substringBefore(':')
        val parts = id.substringAfter(':').let { if (it.isEmpty()) emptyList() else it.split('/') }
        if (volume.isEmpty() || parts.any { it.isEmpty() || it == "." || it == ".." || '\\' in it }) return null
        return ExternalAddress(volume.lowercase(), parts.map(String::lowercase))
    }

    private fun externalAddress(node: OperationNode): ExternalAddress? {
        val volume: String
        val parts: List<String>
        when (node) {
            is LocalOperationNode -> {
                volume = node.volumeId ?: return null
                parts = node.segments
            }
            is SafNode -> {
                return safAddress(node.tree, node.id)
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

    private inner class SafNode(
        val tree: Uri, val id: String, val parentId: String? = null,
        private val listedForDeletion: Boolean = false
    ) : OperationNode {
        val uri get() = DocumentsContract.buildDocumentUriUsingTree(tree, id)
        val mime get() = metadata().mime
        override val identity: Any get() = tree to id
        override val name get() = metadata().name
        override val isDirectory get() = metadata().mime == DocumentsContract.Document.MIME_TYPE_DIR
        override val creationTime: Long? get() = null
        override val size get() = metadata().size
        override val lastModified get() = metadata().modified
        override fun propertyInfo(): PropertyInfo = metadata().let {
            PropertyInfo(it.mime == Document.MIME_TYPE_DIR, it.size)
        }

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

        fun canCreateChildren(): Boolean {
            permission(true)
            return metadata().flags and Document.FLAG_DIR_SUPPORTS_CREATE != 0
        }

        fun canRemoveChildren(sources: List<OperationSource>, checkCancellation: () -> Unit): Boolean {
            permission(true)
            val wanted = sources.associateBy {
                (it.item.resource as? DocumentResource)?.documentId ?: return false
            }.toMutableMap()
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id)
            val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_FLAGS)
            return resolver.query(children, columns, null, null, null)?.use { cursor ->
                while (wanted.isNotEmpty() && cursor.moveToNext()) {
                    checkCancellation()
                    val childId = cursor.getString(0)
                    val expected = wanted.remove(childId) ?: continue
                    if (childId == id || childId == DocumentsContract.getTreeDocumentId(tree) ||
                        cursor.getString(1) != expected.item.name || cursor.getInt(2) and Document.FLAG_SUPPORTS_DELETE == 0
                    ) return false
                }
                wanted.isEmpty() && !cursor.extras.getBoolean(DocumentsContract.EXTRA_LOADING, false)
            } ?: false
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

        override suspend fun visitDeletionChildren(visit: suspend (OperationNode) -> Unit) {
            val coroutine = currentCoroutineContext()
            for (child in childEntries(id, coroutine::ensureActive).keys) {
                coroutine.ensureActive()
                visit(SafNode(tree, child, id, listedForDeletion = true))
            }
        }

        override fun namedChild(name: String): OperationNode? {
            val entries = childEntries(id)
            val exact = entries.filterValues { it == name }
            val matches = exact.ifEmpty { entries.filterValues { it.equals(name, ignoreCase = true) } }
            return matches.keys.singleOrNull()?.let { SafNode(tree, it, id) }
        }

        override suspend fun visitPropertyChildren(
            onSkipped: () -> Unit, visit: suspend (OperationNode?, PropertyInfo) -> Unit
        ) {
            val coroutine = currentCoroutineContext()
            permission(false)
            val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id)
            val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE)
            val directories = mutableListOf<String>()
            val seen = hashSetOf<String>()
            val treeRoot = DocumentsContract.getTreeDocumentId(tree)
            val cursor = try {
                resolver.query(uri, columns, null, null, null)
            } catch (_: IllegalArgumentException) {
                // Some providers only accept the basic child projection.
                for (child in childEntries(id, coroutine::ensureActive).keys) {
                    coroutine.ensureActive()
                    val node = SafNode(tree, child, id)
                    val info = try {
                        node.propertyInfo()
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        onSkipped()
                        continue
                    }
                    visit(node, info)
                }
                return
            } ?: throw IOException("Не удалось прочитать каталог SAF")
            cursor.use {
                val typeColumn = it.getColumnIndex(Document.COLUMN_MIME_TYPE)
                val sizeColumn = it.getColumnIndex(Document.COLUMN_SIZE)
                while (it.moveToNext()) {
                    coroutine.ensureActive()
                    val child = it.getString(0) ?: throw IOException("Идентификатор документа недоступен")
                    if (child == id || child == treeRoot || !seen.add(child)) throw IOException("Некорректная структура дерева SAF")
                    val type = if (typeColumn >= 0) it.getString(typeColumn) else null
                    if (type == Document.MIME_TYPE_DIR) directories.add(child)
                    else if (type != null && sizeColumn >= 0) visit(null, PropertyInfo(false, it.getLongOrNull(sizeColumn)?.takeIf { it >= 0 }))
                    else {
                        val node = SafNode(tree, child, id)
                        val info = try {
                            node.propertyInfo()
                        } catch (error: CancellationException) {
                            throw error
                        } catch (_: Exception) {
                            onSkipped()
                            continue
                        }
                        if (info.directory) directories.add(child) else visit(null, info)
                    }
                }
                if (it.extras.getBoolean(DocumentsContract.EXTRA_LOADING, false)) onSkipped()
            }
            for (child in directories) {
                coroutine.ensureActive()
                visit(SafNode(tree, child, id), PropertyInfo(true))
            }
        }

        private fun checkParent() {
            if (parentId != null && id !in childEntries(parentId)) throw IOException("Документ перемещён или удалён")
        }

        fun readUri(): Uri {
            permission(false)
            checkParent()
            openRead().close()
            return uri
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

        private fun deletionMetadata(checkMembership: Boolean = true): SafMetadata {
            permission(true)
            if (checkMembership) checkParent()
            if (id == DocumentsContract.getTreeDocumentId(tree)) throw SecurityException("Корень SAF защищён")
            val current = metadata()
            if (current.flags and Document.FLAG_SUPPORTS_DELETE == 0) {
                throw IOException("Провайдер SAF запрещает удаление")
            }
            return current
        }

        override fun checkDeletion() { deletionMetadata() }
        // The parent listing already proves membership during preparation. Deletion rechecks it.
        override fun prepareDeletion(): Boolean = deletionMetadata(checkMembership = !listedForDeletion).mime == Document.MIME_TYPE_DIR

        override fun deleteEmpty() {
            if (deletionMetadata().mime == Document.MIME_TYPE_DIR && childEntries(id).isNotEmpty()) {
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

internal data class ReplacementStamp(val size: Long, val modified: FileTime, val created: FileTime)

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

    private fun attributes(write: Boolean, candidate: Path = path): BasicFileAttributes {
        access(write)
        if (!candidate.startsWith(root) || root.toRealPath() != root) throw SecurityException("Путь вне разрешённого корня")
        var parent = root
        for (segment in root.relativize(candidate)) {
            parent = parent.resolve(segment)
            if (parent != candidate && Files.isSymbolicLink(parent)) throw SecurityException("Символические ссылки не поддерживаются")
        }
        return Files.readAttributes(candidate, BasicFileAttributes::class.java, NOFOLLOW_LINKS).also {
            if (it.isSymbolicLink) throw SecurityException("Символические ссылки не поддерживаются")
            if (!it.isDirectory && !it.isRegularFile) throw IOException("Неподдерживаемый тип объекта")
        }
    }

    private fun checked(write: Boolean): BasicFileAttributes = attributes(write).also {
        if (key != null && it.fileKey() != key) throw IOException("Объект был заменён")
    }

    override fun children(): List<OperationNode> = listChildren()

    override suspend fun visitDeletionChildren(visit: suspend (OperationNode) -> Unit) {
        val coroutine = currentCoroutineContext()
        if (!isDirectory) throw IOException("Объект не является каталогом")
        Files.newDirectoryStream(path).use { entries ->
            for (child in entries) {
                coroutine.ensureActive()
                visit(LocalOperationNode(root, child, access, volumeId))
            }
        }
    }

    override fun propertyInfo(): PropertyInfo = checked(false).let {
        PropertyInfo(it.isDirectory, if (it.isRegularFile) it.size() else null)
    }

    override suspend fun visitPropertyChildren(
        onSkipped: () -> Unit, visit: suspend (OperationNode?, PropertyInfo) -> Unit
    ) {
        val coroutine = currentCoroutineContext()
        if (!checked(false).isDirectory) throw IOException("Объект не является каталогом")
        Files.newDirectoryStream(path).use { entries ->
            for (child in entries) {
                coroutine.ensureActive()
                val attrs = try {
                    attributes(false, child)
                } catch (_: IOException) {
                    onSkipped()
                    continue
                } catch (_: SecurityException) {
                    onSkipped()
                    continue
                }
                if (attrs.isDirectory) {
                    val node = try {
                        LocalOperationNode(root, child, access, volumeId)
                    } catch (_: IOException) {
                        onSkipped()
                        continue
                    } catch (_: SecurityException) {
                        onSkipped()
                        continue
                    }
                    visit(node, PropertyInfo(true))
                } else visit(null, PropertyInfo(false, attrs.size()))
            }
        }
    }

    private fun listChildren(checkCancellation: () -> Unit = {}): List<OperationNode> {
        if (!isDirectory) throw IOException("Объект не является каталогом")
        return Files.newDirectoryStream(path).use { entries ->
            entries.map { child ->
                checkCancellation()
                LocalOperationNode(root, child, access, volumeId)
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

    override fun namedChild(name: String): OperationNode? = try {
        child(name)
    } catch (_: NoSuchFileException) {
        null
    }

    fun canReplaceWith(source: OperationNode): Boolean = runCatching {
        checkDeletion()
        val attrs = checked(false)
        attrs.isRegularFile && (key != null || attrs.creationTime().toMillis() > 0) &&
            (source !is LocalOperationNode || !Files.isSameFile(source.path, path))
    }.getOrDefault(false)

    fun replacementStamp(): ReplacementStamp =
        checked(false).let { ReplacementStamp(it.size(), it.lastModifiedTime(), it.creationTime()) }

    fun replaceWith(prepared: LocalOperationNode, expected: ReplacementStamp): OperationNode {
        checkDeletion()
        if (prepared.path.parent != path.parent || !prepared.checked(true).isRegularFile ||
            !checked(true).isRegularFile || replacementStamp() != expected
        ) throw IOException("Объект назначения изменился")
        Files.move(prepared.path, path, ATOMIC_MOVE, REPLACE_EXISTING)
        return LocalOperationNode(root, path, access, volumeId)
    }

    override fun openRead(): java.io.InputStream {
        checked(false)
        return Channels.newInputStream(Files.newByteChannel(path, StandardOpenOption.READ, NOFOLLOW_LINKS))
    }

    fun openReadDescriptor(): ParcelFileDescriptor {
        if (!checked(false).isRegularFile) throw IOException("Объект не является файлом")
        val closeOnExec = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) OsConstants.O_CLOEXEC else 0
        val flags = OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK or closeOnExec
        val descriptor = Os.open(path.toString(), flags, 0)
        try {
            checked(false)
            val current = Os.lstat(path.toString())
            val opened = Os.fstat(descriptor)
            if (opened.st_dev != current.st_dev || opened.st_ino != current.st_ino || !OsConstants.S_ISREG(opened.st_mode)) {
                throw IOException("Объект был заменён")
            }
            return ParcelFileDescriptor.dup(descriptor)
        } finally {
            Os.close(descriptor)
        }
    }

    override fun openWrite(): java.io.OutputStream {
        checked(true)
        return Channels.newOutputStream(Files.newByteChannel(path, StandardOpenOption.WRITE, NOFOLLOW_LINKS))
    }

    fun canCreateChildren(): Boolean = checked(true).isDirectory && Files.isWritable(path)

    fun canRemove(): Boolean {
        checked(true)
        return path != root && Files.isWritable(path.parent)
    }

    override fun create(name: String, directory: Boolean): OperationNode {
        validateOperationName(name)
        checked(true)
        val child = path.resolve(name)
        if (directory) Files.createDirectory(child) else Files.createFile(child)
        return LocalOperationNode(root, child, access, volumeId)
    }

    override fun checkDeletion() { prepareDeletion() }

    override fun prepareDeletion(): Boolean {
        val directory = checked(true).isDirectory
        if (path == root) throw SecurityException("Корень накопителя защищён")
        if (!Files.isWritable(path.parent)) throw SecurityException("Нет разрешения на изменение каталога")
        return directory
    }

    override fun deleteEmpty() {
        checkDeletion()
        Files.delete(path)
    }
}
