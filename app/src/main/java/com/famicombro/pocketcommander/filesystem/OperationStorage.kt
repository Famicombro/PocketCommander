package com.famicombro.pocketcommander.filesystem

import com.famicombro.pocketcommander.R.string as Msg
import com.famicombro.pocketcommander.appText
import com.famicombro.pocketcommander.workerError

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
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.SimpleFileVisitor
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
        throw IOException(appText(Msg.pc_invalid_file_name))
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
            throw IOException(appText(Msg.pc_zip_archive_is_damaged_or_uses), error)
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
            return use(LocalOperationNode(root, file, stagedArchive = true))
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

    fun createFolder(location: BrowserLocation, name: String): NameChange {
        val parent = directory(location)
        if (parent !is AdbNode) return parent.create(name, directory = true).asNameChange()
        val target = ProtectedTarget.connect(parent, context.noBackupFilesDir)
        return try { target.create(name, true).asNameChange() } finally { target.release() }
    }

    suspend fun rename(source: OperationSource, name: String): NameChange {
        validateOperationName(name)
        val node = source(source)
        val parent = directory(source.parent)
        if (node.name == name) return node.asNameChange()
        if (node is AdbNode && parent is AdbNode) {
            val token = writePermits.state.value[node.mode]
            val target = ProtectedTarget.connect(parent, context.noBackupFilesDir, token)
            var changed: NameChange? = null
            try {
                FileOperations().copy(node.forRemoval(token), target, move = true, targetName = name,
                    onCompleted = { changed = it.asNameChange() })
                return requireNotNull(changed)
            } finally { target.release() }
        }
        return renameInDirectory(node, parent, name)
    }

    internal suspend fun renameInDirectory(node: OperationNode, parent: OperationNode, name: String): NameChange {
        val caseOnly = node.name.equals(name, ignoreCase = true) &&
            (parent !is LocalOperationNode || Files.exists(parent.path.resolve(name), NOFOLLOW_LINKS))
        if (caseOnly) {
            if (node is LocalOperationNode && parent is LocalOperationNode) {
                val target = parent.path.resolve(name)
                if (Files.isSymbolicLink(target) || !Files.isSameFile(node.path, target))
                    throw FileAlreadyExistsException(name)
            }
            if (parent.children().any { it.name == name }) throw FileAlreadyExistsException(name)
        }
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
                throw IOException(appText(Msg.pc_could_not_finish_changing_case_check, temporaryName, workerError(error.message.orEmpty())), error)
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

        if (oldRoot is BrowserLocation.Shared && location is BrowserLocation.Adb) {
            val shared = location.origin ?: return null
            if (!oldRoot.volume.matches(shared.volume)) return null
            return newSegments(oldRoot.segments, shared.segments)?.let { shared.copy(segments = it) }
        }
        return when {
            oldRoot is BrowserLocation.Adb && location is BrowserLocation.Adb && oldRoot.mode == location.mode ->
                newSegments(oldRoot.parts, location.parts)?.let { location.copy(parts = it) }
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
        if (node.isDirectory) throw IOException(appText(Msg.pc_select_a_file))
        val mime = if (forInstallation) APK_MIME_TYPE else when (node) {
            is SafNode -> node.mime
            else -> null
        }?.takeUnless { it.isBlank() || it == "application/octet-stream" }
            ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(node.name.substringAfterLast('.', "").lowercase())
            ?: "application/octet-stream"
        val uri = when (node) {
            is AdbNode -> OpenFileProvider.register(context, node, mime)
            is SafNode -> node.readUri()
            is LocalOperationNode -> OpenFileProvider.register(context, node, mime)
            else -> error(appText(Msg.unsupported_storage))
        }
        return OpenTarget(uri, mime)
    }

    private fun OperationNode.asNameChange(): NameChange = when (this) {
        is ProtectedTarget, is AdbNode -> NameChange(identity.toString(), name)
        is LocalOperationNode -> NameChange(path.toString(), name)
        is SafNode -> NameChange(uri.toString(), name, id)
        else -> error(appText(Msg.unsupported_storage))
    }

    fun source(source: OperationSource, requireUnchanged: Boolean = true): OperationNode {
        val expected = source.item
        val parent = directory(source.parent)
        val entries = when (parent) {
            is LocalOperationNode -> listOf(parent.child(expected.name))
            is AdbNode -> parent.listedChildren()
            else -> parent.children()
        }
        val node = entries.singleOrNull { node ->
            val matches = when (node) {
                is AdbNode -> node.identity == expected.resource.id
                is LocalOperationNode -> node.path == java.io.File(expected.resource.id).toPath().toAbsolutePath().normalize()
                is SafNode -> node.id == (expected.resource as? DocumentResource)?.documentId
                else -> false
            }
            matches && node.name == expected.name && node.isDirectory == expected.isDirectory
        } ?: throw IOException(appText(Msg.pc_could_not_verify_the_source_name))
        if (requireUnchanged) {
            val modified = when (node) {
                is AdbNode -> node.lastModified
                is LocalOperationNode -> node.listingModified
                is SafNode -> node.lastModified
                else -> null
            }
            if ((expected.size != null && node.size != expected.size) ||
                (expected.lastModified != null && modified != expected.lastModified)
            ) throw IOException(appText(Msg.pc_size_or_modification_time_changed_refresh))
        }
        return node
    }

    internal fun canPasteIn(location: BrowserLocation): Boolean {
        if (location !is BrowserLocation.Adb) return canCreateIn(location)
        // Menu eligibility only. The live PROBE belongs to copyDestination, where errors reach the user.
        return writePermits.canWriteIn(location.mode, location.parts)
    }

    fun copyDestination(location: BrowserLocation, token: Any?): OperationNode {
        val target = directory(location)
        if (target !is AdbNode) return target
        return ProtectedTarget.connect(target, context.noBackupFilesDir, token)
    }

    internal fun canCreateIn(location: BrowserLocation): Boolean =
        if (location is BrowserLocation.Adb) canPasteIn(location)
        else directory(location).capabilities()?.allows(Ability.CREATE_DIRECTORY) == true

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
                is AdbNode -> writePermits.canWriteIn(parent.mode, parent.parts)
                else -> false
            }
        }
    }

    fun directory(location: BrowserLocation): OperationNode {
        return when (location) {
            BrowserLocation.Home, BrowserLocation.Volumes -> throw IOException(appText(Msg.pc_select_a_destination_folder))
            is BrowserLocation.Archive -> throw IOException(appText(Msg.pc_archive_is_read_only))
            is BrowserLocation.Private -> localDirectory(context.filesDir.toPath(), location.segments, appPrivate = true) {}
            is BrowserLocation.Adb -> AdbNode.directory(location.parts, mode = location.mode)
            is BrowserLocation.Shared -> localDirectory(
                location.volume.root.toPath(), location.segments,
                if (location.volume.primary) "primary" else location.volume.uuid
            ) { write ->
                shared.requireReadable(location.volume)
                if (write && (Environment.getExternalStorageState(location.volume.root) != Environment.MEDIA_MOUNTED ||
                        (Build.VERSION.SDK_INT < 30 && context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED))
                ) throw SecurityException(appText(Msg.pc_storage_is_read_only_or_requires))
            }
            is BrowserLocation.Saf -> {
                val tree = location.treeUri.toUri()
                if (tree.scheme != "content" || !DocumentsContract.isTreeUri(tree) ||
                    DocumentsContract.getTreeDocumentId(tree) != location.rootId
                ) throw SecurityException(appText(Msg.pc_invalid_saf_tree))
                var node = SafNode(tree, location.rootId)
                for (folder in location.folders) {
                    node = node.children().filterIsInstance<SafNode>().singleOrNull { it.id == folder.id && it.isDirectory }
                        ?: throw IOException(appText(Msg.pc_saf_folder_unavailable))
                }
                node.requireDirectory()
                node
            }
        }
    }

    /** Returns whether the target is the source's parent, including supported SAF aliases. */
    fun checkTransfer(source: OperationNode, target: OperationNode, destination: BrowserLocation): Boolean {
        if (target is ProtectedTarget) {
            source.requireSeparate(target)
            return source.address.external?.let { it.copy(parts = it.parts.dropLast(1)) == target.address.external } == true
        }
        if (source is AdbNode) {
            source.requireSeparate(target)
            if (destination is BrowserLocation.Private) return false
            val address = target.address.external ?: throw IOException(appText(Msg.pc_could_not_verify_destination_folder))
            if (address.parts.firstOrNull() == "android" && address.parts.getOrNull(1) in setOf("data", "obb"))
                throw IOException(appText(Msg.pc_select_a_regular_folder_outside_android))
            if (source.address.external == null) return false
        }
        return when {
            source is LocalOperationNode && target is LocalOperationNode -> {
                validateLocalTransfer(source.path, target.path)
                source.path.parent == target.path
            }
            source is SafNode && target is SafNode && source.tree == target.tree -> {
                val location = destination as BrowserLocation.Saf
                if (source.id == target.id || location.folders.any { it.id == source.id }) {
                    throw IOException(appText(Msg.pc_cannot_copy_a_folder_into_its))
                }
                source.parentId == target.id
            }
            else -> {
                val origin = source.address.external
                val directory = target.address.external
                if (origin == null || directory == null) {
                    throw IOException(appText(Msg.pc_could_not_verify_that_source_and))
                }
                if (origin == directory || origin.containsChild(directory)) {
                    throw IOException(appText(Msg.pc_cannot_copy_an_item_to_itself))
                }
                origin.volume == directory.volume && directory.parts == origin.parts.dropLast(1)
            }
        }
    }

    fun transferIdentity(node: OperationNode): Any =
        node.address.external ?: node.address.document ?: node.identity

    private fun externalLocation(location: BrowserLocation): ExternalAddress? = when (location) {
        is BrowserLocation.Shared -> {
            val volume = if (location.volume.primary) "primary" else location.volume.uuid
            volume?.let { ExternalAddress(it.lowercase(), location.segments.map(String::lowercase)) }
        }
        is BrowserLocation.Saf -> safAddress(location.treeUri.toUri(), location.documentId)
        else -> null
    }

    private fun safAddress(tree: Uri, id: String) = externalDocumentAddress(tree.authority, id)

    private fun localDirectory(
        root: Path,
        segments: List<String>,
        volumeId: String? = null,
        appPrivate: Boolean = false,
        check: (Boolean) -> Unit
    ): LocalOperationNode {
        check(false)
        val base = root.toRealPath()
        val path = segments.fold(base) { parent, segment ->
            validateOperationName(segment)
            parent.resolve(segment)
        }
        return LocalOperationNode(base, path, check, volumeId, appPrivate = appPrivate).also {
            if (!it.isDirectory) throw IOException(appText(Msg.pc_folder_unavailable))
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
        override val address get() = ObjectAddress(external = safAddress(tree, id),
            document = tree.authority to id, tree = tree.toString())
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
                throw SecurityException(appText(if (write) Msg.saf_write_denied else Msg.saf_read_denied))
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
                    it.getString(0) ?: throw IOException(appText(Msg.pc_document_name_unavailable)),
                    it.getString(1) ?: throw IOException(appText(Msg.pc_document_type_unavailable)),
                    it.getInt(2), it.getLongOrNull(3)?.takeIf { value -> value >= 0 },
                    it.getLongOrNull(4)?.takeIf { value -> value > 0 }
                )
            } ?: throw IOException(appText(Msg.pc_document_unavailable))
        }

        override fun capabilities(): ProviderAccess {
            val grant = treeGrant(context.liveTreeModes(tree))
            if (grant == Grant.NONE) return ProviderAccess(ProviderKind.SAF, emptySet(), grant)
            val current = metadata()
            return safAccess(current.mime == Document.MIME_TYPE_DIR, current.flags,
                id == DocumentsContract.getTreeDocumentId(tree), grant)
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
                wanted.isEmpty() && !cursor.extras.getBoolean(DocumentsContract.EXTRA_LOADING, false) &&
                    cursor.extras.getString(DocumentsContract.EXTRA_ERROR) == null
            } ?: false
        }

        fun requireDirectory() {
            if (!isDirectory) throw IOException(appText(Msg.pc_document_is_not_a_folder))
        }

        private fun childEntries(document: String, checkCancellation: () -> Unit = {}): Map<String, String> {
            permission(false)
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, document)
            val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME)
            return resolver.query(children, columns, null, null, null)?.use {
                val found = linkedMapOf<String, String>()
                while (it.moveToNext()) {
                    checkCancellation()
                    val child = it.getString(0) ?: throw IOException(appText(Msg.pc_document_id_unavailable))
                    if (child in found || child == document || child == DocumentsContract.getTreeDocumentId(tree)) {
                        throw IOException(appText(Msg.pc_invalid_saf_tree_structure))
                    }
                    found[child] = it.getString(1) ?: throw IOException(appText(Msg.pc_document_name_unavailable))
                }
                if (it.extras.getBoolean(DocumentsContract.EXTRA_LOADING, false)) throw IOException(appText(Msg.pc_folder_is_still_loading))
                if (it.extras.getString(DocumentsContract.EXTRA_ERROR) != null) throw IOException(appText(Msg.pc_saf_folder_read_error))
                found
            } ?: throw IOException(appText(Msg.pc_could_not_read_saf_folder))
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
            } ?: throw IOException(appText(Msg.pc_could_not_read_saf_folder))
            cursor.use {
                val typeColumn = it.getColumnIndex(Document.COLUMN_MIME_TYPE)
                val sizeColumn = it.getColumnIndex(Document.COLUMN_SIZE)
                while (it.moveToNext()) {
                    coroutine.ensureActive()
                    val child = it.getString(0) ?: throw IOException(appText(Msg.pc_document_id_unavailable))
                    if (child == id || child == treeRoot || !seen.add(child)) throw IOException(appText(Msg.pc_invalid_saf_tree_structure))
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
                if (it.extras.getBoolean(DocumentsContract.EXTRA_LOADING, false) ||
                    it.extras.getString(DocumentsContract.EXTRA_ERROR) != null) onSkipped()
            }
            for (child in directories) {
                coroutine.ensureActive()
                visit(SafNode(tree, child, id), PropertyInfo(true))
            }
        }

        private fun checkParent() {
            if (parentId != null && id !in childEntries(parentId)) throw IOException(appText(Msg.pc_document_moved_or_deleted))
        }

        fun readUri(): Uri {
            permission(false)
            checkParent()
            openRead().close()
            return uri
        }

        override fun openRead(): java.io.InputStream {
            permission(false)
            return resolver.openInputStream(uri) ?: throw IOException(appText(Msg.pc_cannot_read_document))
        }

        override fun openWrite(): java.io.OutputStream {
            permission(true)
            checkParent()
            if (!capabilities().allows(Ability.WRITE)) throw IOException(appText(Msg.pc_saf_provider_does_not_allow_writing))
            return resolver.openOutputStream(uri, "w") ?: throw IOException(appText(Msg.pc_cannot_write_document))
        }

        override fun create(name: String, directory: Boolean): OperationNode {
            validateOperationName(name)
            permission(true)
            checkParent()
            if (!capabilities().allows(Ability.CREATE_DIRECTORY)) {
                throw IOException(appText(Msg.pc_saf_provider_does_not_allow_creation))
            }
            val before = childEntries(id)
            if (name in before.values) throw FileAlreadyExistsException(name)
            val mime = if (directory) DocumentsContract.Document.MIME_TYPE_DIR
            else MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
                ?: "application/octet-stream"
            val created = DocumentsContract.createDocument(resolver, uri, mime, name)
                ?: throw IOException(appText(Msg.pc_could_not_create_document))
            val childId = DocumentsContract.getDocumentId(created)
            if (created.authority != tree.authority || childId == id || childId in before) {
                throw IOException(appText(Msg.pc_provider_returned_an_existing_or_unrelated))
            }
            val after = childEntries(id)
            if (childId !in after) throw IOException(appText(Msg.pc_new_document_not_found_in_folder))
            val child = SafNode(tree, childId, id)
            val nameChanged = after[childId] != name
            val occupied = after.any { (otherId, otherName) ->
                otherId != childId && otherName.equals(name, ignoreCase = nameChanged)
            }
            if (occupied || nameChanged || child.isDirectory != directory) {
                child.deleteEmpty()
                if (occupied) throw FileAlreadyExistsException(name)
                throw IOException(appText(Msg.pc_provider_changed_the_new_document_name))
            }
            return child
        }

        private fun deletionMetadata(checkMembership: Boolean = true): SafMetadata {
            permission(true)
            if (checkMembership) checkParent()
            if (id == DocumentsContract.getTreeDocumentId(tree)) throw SecurityException(appText(Msg.pc_saf_root_is_protected))
            val current = metadata()
            if (current.flags and Document.FLAG_SUPPORTS_DELETE == 0) {
                throw IOException(appText(Msg.pc_saf_provider_does_not_allow_deletion))
            }
            return current
        }

        override fun checkDeletion() { deletionMetadata() }
        // The parent listing already proves membership during preparation. Deletion rechecks it.
        override fun prepareDeletion(): Boolean = deletionMetadata(checkMembership = !listedForDeletion).mime == Document.MIME_TYPE_DIR

        override fun deleteEmpty() {
            if (deletionMetadata().mime == Document.MIME_TYPE_DIR && childEntries(id).isNotEmpty()) {
                throw IOException(appText(Msg.pc_folder_changed_and_is_not_empty))
            }
            if (!DocumentsContract.deleteDocument(resolver, uri)) throw IOException(appText(Msg.pc_document_not_deleted))
        }
    }
}

internal fun validateLocalTransfer(source: Path, destination: Path) {
    if (destination.startsWith(source)) {
        throw IOException(appText(Msg.pc_cannot_copy_an_item_to_itself))
    }
}

internal data class ReplacementStamp(val size: Long, val modified: FileTime, val created: FileTime)

internal class LocalOperationNode(
    private val root: Path,
    val path: Path,
    private val access: (Boolean) -> Unit = {},
    val volumeId: String? = null,
    private val stagedArchive: Boolean = false,
    private val appPrivate: Boolean = false
) : OperationNode {
    private companion object {
        val privateNamespace = Any()
    }

    private inline fun <T> mutateNamespace(action: () -> T): T =
        if (appPrivate) synchronized(privateNamespace, action) else action()

    internal suspend fun trySystemMove(
        destination: LocalOperationNode,
        name: String,
        moveNative: (String, String, String, String, LongArray) -> Int = NativeRename::move
    ): LocalOperationNode? {
        // Shared Android mounts may report failure for native rename with provider-specific
        // semantics. Select verified transfer before any native mutation on these mounts.
        if (!appPrivate || !destination.appPrivate || root != destination.root ||
            stagedArchive || destination.stagedArchive
        ) return null
        if (!NativeRename.available) return tryPrivateMove(destination, name)
        validateOperationName(name)
        val coroutine = currentCoroutineContext()
        val sourceParent = path.parent ?: throw SecurityException(appText(Msg.pc_storage_root_is_protected))
        val target = destination.path.resolve(name)
        if (target.parent != destination.path) throw IOException(appText(Msg.pc_invalid_file_name))

        checkDeletion()
        requireSeparate(destination)
        if (!destination.checked(true).isDirectory || !Files.isWritable(destination.path))
            throw java.nio.file.AccessDeniedException(destination.path.toString())
        val sourceDirectory = NativeRename.identity(sourceParent.toString())
        val targetDirectory = NativeRename.identity(destination.path.toString())
        val original = NativeRename.identity(path.toString())
        val beforeTarget = NativeRename.destinationStamp(target.toString())
        checked(true)
        destination.checked(true)
        coroutine.ensureActive()
        val errno = moveNative(sourceParent.toString(), this.name, destination.path.toString(), name,
            longArrayOf(sourceDirectory[0], sourceDirectory[1], targetDirectory[0], targetDirectory[1], original[0], original[1], original[2]))
        return when (NativeRename.outcome(errno)) {
            NativeMoveOutcome.MOVED -> {
                destination.checked(false)
                val moved = destination.at(target)
                if (!NativeRename.sameObject(original, NativeRename.identity(target.toString())) ||
                    !NativeRename.sameObject(targetDirectory, NativeRename.identity(destination.path.toString())))
                    throw IOException(appText(Msg.pc_destination_item_changed))
                moved
            }
            NativeMoveOutcome.CONFLICT -> null
            NativeMoveOutcome.FALLBACK -> {
                checked(true)
                destination.checked(true)
                requireSeparate(destination)
                val afterTarget = NativeRename.destinationStamp(target.toString())
                if (!original.contentEquals(NativeRename.identity(path.toString())) ||
                    !NativeRename.sameObject(sourceDirectory, NativeRename.identity(sourceParent.toString())) ||
                    !NativeRename.sameObject(targetDirectory, NativeRename.identity(destination.path.toString())) ||
                    !beforeTarget.contentEquals(afterTarget))
                    throw IOException(appText(Msg.pc_destination_item_changed))
                if (errno == NativeRename.INVALID_ARGUMENT) {
                    android.util.Log.i("PocketNativeRename", "renameat2 rejected RENAME_NOREPLACE (errno 22); verified transfer")
                    return null
                }
                tryPrivateMove(destination, name)
            }
            NativeMoveOutcome.FAILED -> {
                val message = if (errno < 0) Msg.pc_native_move_validation_failed else Msg.pc_native_move_failed
                throw IOException(appText(message, kotlin.math.abs(errno)))
            }
        }
    }

    // ATOMIC_MOVE may overwrite. Only the app-owned namespace can be checked and mutated under one lock.
    internal suspend fun tryPrivateMove(
        destination: LocalOperationNode,
        name: String,
        moveAtomically: (Path, Path) -> Unit = { from, to -> Files.move(from, to, ATOMIC_MOVE) }
    ): LocalOperationNode? {
        if (!appPrivate || !destination.appPrivate || root != destination.root) return null
        validateOperationName(name)
        val coroutine = currentCoroutineContext()
        return mutateNamespace {
            checkDeletion()
            requireSeparate(destination)
            if (!destination.checked(true).isDirectory || !Files.isWritable(destination.path))
                throw java.nio.file.AccessDeniedException(destination.path.toString())
            val target = destination.path.resolve(name)
            if (target.parent != destination.path) throw IOException(appText(Msg.pc_invalid_file_name))
            if (entryExists(target)) return null // The existing conflict policy handles this case.
            val before = checked(true)
            if (before.isDirectory) {
                Files.walkFileTree(path, object : SimpleFileVisitor<Path>() {
                    override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                        coroutine.ensureActive()
                        return FileVisitResult.CONTINUE
                    }

                    override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                        coroutine.ensureActive()
                        if (attrs.isSymbolicLink)
                            throw SecurityException(appText(Msg.pc_symbolic_links_are_not_supported))
                        if (!attrs.isRegularFile) throw IOException(appText(Msg.pc_unsupported_item_type))
                        return FileVisitResult.CONTINUE
                    }
                })
            }
            coroutine.ensureActive()
            checked(true)
            destination.checked(true)
            if (entryExists(target)) return null
            try {
                moveAtomically(path, target)
            } catch (error: AtomicMoveNotSupportedException) {
                // Retry by copying only after an explicit unsupported result and an unchanged namespace.
                destination.checked(true)
                if (sameMoveObject(before, checked(true)) && !entryExists(target)) return null
                throw error
            }
            val after = destination.attributes(false, target)
            if (entryExists(path) || !sameMoveObject(before, after))
                throw IOException(appText(Msg.pc_destination_item_changed))
            destination.at(target)
        }
    }

    private fun entryExists(candidate: Path): Boolean = try {
        Files.readAttributes(candidate, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        true
    } catch (_: NoSuchFileException) {
        false
    }

    private fun sameMoveObject(before: BasicFileAttributes, after: BasicFileAttributes): Boolean =
        before.fileKey()?.let { it == after.fileKey() } ?: (
            before.isDirectory == after.isDirectory && before.size() == after.size() &&
                before.creationTime() == after.creationTime() && before.lastModifiedTime() == after.lastModifiedTime()
            )

    private fun at(candidate: Path) = LocalOperationNode(root, candidate, access, volumeId, appPrivate = appPrivate)
    val segments: List<String> get() = if (path == root) emptyList() else root.relativize(path).map { it.toString() }
    override val name: String get() = path.fileName.toString()
    private val key = attributes(false).fileKey()
    override val identity: Any get() = path
    override val address get() = ObjectAddress(local = path, appPrivate = appPrivate,
        isolatedArchiveSource = stagedArchive, external = volumeId?.let {
        ExternalAddress(it.lowercase(), segments.map(String::lowercase))
    })

    override fun capabilities(): ProviderAccess {
        val attrs = checked(false)
        val writable = try {
            access(true)
            true
        } catch (_: SecurityException) {
            false
        } catch (_: java.nio.file.AccessDeniedException) {
            false
        }
        val supported = buildSet {
            add(if (attrs.isDirectory) Ability.LIST else Ability.READ)
            add(Ability.WRITE)
            if (attrs.isDirectory) add(Ability.CREATE_DIRECTORY)
            if (path != root) {
                add(Ability.DELETE)
                add(Ability.RENAME)
                if (attrs.isRegularFile && (key != null || attrs.creationTime().toMillis() > 0))
                    add(Ability.SAFE_REPLACE)
            }
        }
        val permitted = buildSet {
            if (Files.isReadable(path)) add(if (attrs.isDirectory) Ability.LIST else Ability.READ)
            if (writable && Files.isWritable(path)) {
                add(Ability.WRITE)
                if (attrs.isDirectory) add(Ability.CREATE_DIRECTORY)
            }
            if (writable && path != root && Files.isWritable(path.parent)) {
                add(Ability.DELETE)
                add(Ability.RENAME)
                add(Ability.SAFE_REPLACE)
            }
        }
        return ProviderAccess(ProviderKind.DIRECT, supported, if (writable) Grant.READ_WRITE else Grant.READ_ONLY, permitted)
    }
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
        if (!candidate.startsWith(root) || root.toRealPath() != root) throw SecurityException(appText(Msg.pc_path_outside_allowed_root))
        var parent = root
        for (segment in root.relativize(candidate)) {
            parent = parent.resolve(segment)
            if (parent != candidate && Files.isSymbolicLink(parent)) throw SecurityException(appText(Msg.pc_symbolic_links_are_not_supported))
        }
        return Files.readAttributes(candidate, BasicFileAttributes::class.java, NOFOLLOW_LINKS).also {
            if (it.isSymbolicLink) throw SecurityException(appText(Msg.pc_symbolic_links_are_not_supported))
            if (!it.isDirectory && !it.isRegularFile) throw IOException(appText(Msg.pc_unsupported_item_type))
        }
    }

    private fun checked(write: Boolean): BasicFileAttributes = attributes(write).also {
        if (key != null && it.fileKey() != key) throw IOException(appText(Msg.pc_item_was_replaced))
    }

    override fun children(): List<OperationNode> = listChildren()

    override suspend fun visitDeletionChildren(visit: suspend (OperationNode) -> Unit) {
        val coroutine = currentCoroutineContext()
        if (!isDirectory) throw IOException(appText(Msg.pc_item_is_not_a_folder))
        Files.newDirectoryStream(path).use { entries ->
            for (child in entries) {
                coroutine.ensureActive()
                visit(at(child))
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
        if (!checked(false).isDirectory) throw IOException(appText(Msg.pc_item_is_not_a_folder))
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
                        at(child)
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
        if (!isDirectory) throw IOException(appText(Msg.pc_item_is_not_a_folder))
        return Files.newDirectoryStream(path).use { entries ->
            entries.map { child ->
                checkCancellation()
                at(child)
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
        return at(path.resolve(name))
    }

    override fun namedChild(name: String): OperationNode? = try {
        child(name)
    } catch (_: NoSuchFileException) {
        null
    }

    override fun prepareReplacement(source: OperationNode): SafeReplacement? {
        if (!capabilities().allows(Ability.SAFE_REPLACE) ||
            source.address.relation(address) != Relation.DISTINCT) return null
        val expected = replacementStamp()
        return SafeReplacement { prepared ->
            source.requireSeparate(this)
            replaceWith(prepared as? LocalOperationNode ?: throw IOException(appText(Msg.pc_unknown_copy_type)), expected)
        }
    }

    private fun replacementStamp(): ReplacementStamp =
        checked(false).let { ReplacementStamp(it.size(), it.lastModifiedTime(), it.creationTime()) }

    private fun replaceWith(prepared: LocalOperationNode, expected: ReplacementStamp): OperationNode = mutateNamespace {
        checkDeletion()
        if (prepared.path.parent != path.parent || !prepared.checked(true).isRegularFile ||
            !checked(true).isRegularFile || replacementStamp() != expected
        ) throw IOException(appText(Msg.pc_destination_item_changed))
        Files.move(prepared.path, path, ATOMIC_MOVE, REPLACE_EXISTING)
        at(path)
    }

    override fun openRead(): java.io.InputStream {
        checked(false)
        return Channels.newInputStream(Files.newByteChannel(path, StandardOpenOption.READ, NOFOLLOW_LINKS))
    }

    fun openReadDescriptor(): ParcelFileDescriptor {
        if (!checked(false).isRegularFile) throw IOException(appText(Msg.pc_item_is_not_a_file))
        val closeOnExec = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) OsConstants.O_CLOEXEC else 0
        val flags = OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK or closeOnExec
        val descriptor = Os.open(path.toString(), flags, 0)
        try {
            checked(false)
            val current = Os.lstat(path.toString())
            val opened = Os.fstat(descriptor)
            if (opened.st_dev != current.st_dev || opened.st_ino != current.st_ino || !OsConstants.S_ISREG(opened.st_mode)) {
                throw IOException(appText(Msg.pc_item_was_replaced))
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

    fun canRemove(): Boolean {
        checked(true)
        return path != root && Files.isWritable(path.parent)
    }

    override fun create(name: String, directory: Boolean): OperationNode = mutateNamespace {
        validateOperationName(name)
        checked(true)
        val child = path.resolve(name)
        if (directory) Files.createDirectory(child) else Files.createFile(child)
        at(child)
    }

    override fun checkDeletion() { prepareDeletion() }

    override fun prepareDeletion(): Boolean {
        val directory = checked(true).isDirectory
        if (path == root) throw SecurityException(appText(Msg.pc_storage_root_is_protected))
        if (!Files.isWritable(path.parent)) throw SecurityException(appText(Msg.pc_no_permission_to_modify_folder))
        return directory
    }

    override fun deleteEmpty(): Unit = mutateNamespace {
        checkDeletion()
        Files.delete(path)
    }
}
