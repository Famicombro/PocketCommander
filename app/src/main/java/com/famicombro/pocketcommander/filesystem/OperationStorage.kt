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
import android.system.ErrnoException
import java.io.FileOutputStream
import java.nio.channels.FileChannel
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
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.channels.Channels
import java.nio.file.AccessDeniedException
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
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipException

internal data class OperationSource(val parent: BrowserLocation, val item: FileItem)

internal data class NameChange(val id: String, val name: String, val documentId: String? = null)

internal fun validateOperationName(name: String) {
    if (name.isBlank() || name == "." || name == ".." || name.any { it == '/' || it == '\\' || it.isISOControl() }) {
        throw IOException(appText(Msg.pc_invalid_file_name))
    }
}

internal class SafTransferListings {
    // Shared only by the nodes of one transfer, never across mounts or operations.
    private val probes = mutableMapOf<String, Lazy<DestinationFs>>()
    fun probe(key: String, load: () -> DestinationFs): Lazy<DestinationFs> =
        probes.getOrPut(key) { lazy(load) }

    private val entries = mutableMapOf<Pair<Uri, String>, SafChildIndex>()

    fun children(tree: Uri, parent: String, load: () -> Map<String, String>): SafChildIndex =
        entries.getOrPut(tree to parent) { SafChildIndex(load()) }

    fun invalidate(tree: Uri, parent: String) {
        entries.remove(tree to parent)
    }

    fun removed(tree: Uri, parent: String, id: String) {
        entries[tree to parent]?.remove(id)
        entries.remove(tree to id)
    }
}

internal class SafChildIndex(initial: Map<String, String>) {
    private val ids = initial.toMutableMap()
    private val nameCounts = initial.values.groupingBy { it }.eachCount().toMutableMap()

    private val foldedNames = initial.values
        .groupingBy { it.lowercase(Locale.ROOT) }.eachCount().toMutableMap()

    fun names(): List<String> = ids.values.toList()
    fun containsId(id: String): Boolean = id in ids
    fun containsName(name: String, fs: DestinationFs = DestinationFs.UNKNOWN): Boolean =
        name in nameCounts || (fs != DestinationFs.UNKNOWN && hasNameIgnoringCase(name))
    fun hasNameIgnoringCase(name: String): Boolean = name.lowercase(Locale.ROOT) in foldedNames

    fun add(id: String, name: String) {
        check(ids.putIfAbsent(id, name) == null)
        nameCounts[name] = (nameCounts[name] ?: 0) + 1
        val normalizedName = name.lowercase(Locale.ROOT)
        foldedNames[normalizedName] = (foldedNames[normalizedName] ?: 0) + 1
    }

    fun remove(id: String) {
        val name = ids.remove(id) ?: return
        nameCounts.decrement(name)
        foldedNames.decrement(name.lowercase(Locale.ROOT))
    }

    private fun MutableMap<String, Int>.decrement(key: String) {
        val count = getValue(key)
        if (count == 1) remove(key) else this[key] = count - 1
    }
}

internal class OperationStorage(private val context: Context) {
    private val shared = SharedStorageAccess(context)
    private val resolver = context.contentResolver
    internal val temporaryCache by lazy { OperationCache.get(context.cacheDir) }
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
            logOperationFailure(FailureEvent.ARCHIVE_INDEX, error)
            Result.failure(error)
        }
    }

    suspend fun <T> withArchive(
        archive: OperationSource, onBytes: (Int) -> Unit = {}, onCleanup: () -> Unit = {},
        use: suspend (ArchiveEntry, (ArchiveEntry, String) -> OperationNode) -> T
    ): T {
        val source = source(archive)
        try {
            return temporaryCache.create(expectedBytes = source.size).use { stage ->
                ZipArchive.withPrivateSnapshot(stage.directory, source::openRead, onBytes, onCleanup, archiveFormat(source.name) ?: ZipArchive, use)
            }
        } catch (error: ZipException) {
            throw IOException(appText(Msg.pc_zip_archive_is_damaged_or_uses), error)
        }
    }

    suspend fun <T> withNewArchive(level: Compression,
        name: String, sources: List<OperationNode>, observer: OperationObserver, onVerify: () -> Unit,
        use: suspend (OperationNode) -> T
    ): T = temporaryCache.withNewArchive(level, name, sources, observer, onVerify, use)


    fun createFolder(location: BrowserLocation, name: String): NameChange {
        val parent = directory(location)
        if (parent !is AdbNode) return parent.create(name, directory = true).asNameChange()
        val target = ProtectedTarget.connect(parent, context.noBackupFilesDir, cache = temporaryCache)
        return try { target.create(name, true).asNameChange() } finally { target.release() }
    }

    suspend fun rename(source: OperationSource, name: String): NameChange {
        validateOperationName(name)
        val node = source(source)
        val parent = directory(source.parent)
        if (node.name == name) return node.asNameChange()
        if (node is AdbNode && parent is AdbNode) {
            val token = writePermits.state.value[node.mode]
            val target = ProtectedTarget.connect(parent, context.noBackupFilesDir, token, cache = temporaryCache)
            var changed: NameChange? = null
            try {
                FileOperations().copy(node.forRemoval(token), target, TransferOptions(move = true, targetName = name),
                    onCompleted = { changed = it.asNameChange() })
                return requireNotNull(changed)
            } finally { target.release() }
        }
        return renameInDirectory(node, parent, name)
    }

    internal suspend fun renameInDirectory(node: OperationNode, parent: OperationNode, name: String): NameChange {
        parent.destinationFs.checkName(name)
        if (node is SafNode && parent is SafNode) {
            node.tryRename(parent, name)?.let { return it.asNameChange() }
        }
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
            engine.copy(node, parent, TransferOptions(move = true, targetName = temporaryName), onCompleted = { result = it })
            try {
                engine.copy(result, parent, TransferOptions(move = true, targetName = name), onCompleted = { result = it })
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                throw IOException(appText(Msg.pc_could_not_finish_changing_case_check, temporaryName, workerError(error.message.orEmpty())), error)
            }
        } else {
            engine.copy(node, parent, TransferOptions(move = true, targetName = name), onCompleted = { result = it })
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

    fun shareStream(node: OperationNode, batch: OpenFileProvider.Batch, check: () -> Unit): ShareStream {
        require(!node.isDirectory)
        if (node is SafNode) {
            val uri = node.readUri()
            return ShareStream(uri.toString(), externalFileMimeType(node.name, resolver.getType(uri)))
        }
        if (node is LocalOperationNode) node.openReadDescriptor().close()
        val mime = externalFileMimeType(node.name, providerMime = null)
        return ShareStream(batch.prepare(node, mime, check).toString(), mime)
    }

    fun openTarget(source: OperationSource, forInstallation: Boolean = false): OpenTarget {
        require(!forInstallation || source.item.isApkFile())
        val node = source(source, requireUnchanged = forInstallation)
        if (node.isDirectory) throw IOException(appText(Msg.pc_select_a_file))
        if (node is SafNode) {
            val uri = node.readUri()
            val mime = if (forInstallation) APK_MIME_TYPE else externalFileMimeType(node.name, resolver.getType(uri))
            return OpenTarget(uri, mime)
        }
        val mime = if (forInstallation) APK_MIME_TYPE else externalFileMimeType(node.name, providerMime = null)
        val uri = when (node) {
            is LocalOperationNode, is AdbNode -> OpenFileProvider.register(context, node, mime)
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

    fun source(
        source: OperationSource, requireUnchanged: Boolean = true, safListings: SafTransferListings? = null
    ): OperationNode {
        val expected = source.item
        val parent = directory(source.parent, safListings)
        val entries = when (parent) {
            is LocalOperationNode -> listOf(parent.child(expected.name))
            is AdbNode -> parent.listedChildren()
            is SafNode -> listOfNotNull((expected.resource as? DocumentResource)?.documentId
                ?.let(parent::listedChild))
            else -> parent.children()
        }
        val node = entries.singleOrNull { node ->
            val matches = when (node) {
                is AdbNode -> node.identity == expected.resource.id
                is LocalOperationNode -> node.path == File(expected.resource.id).toPath().toAbsolutePath().normalize()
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

    fun copyDestination(
        location: BrowserLocation, token: Any?, safListings: SafTransferListings? = null
    ): OperationNode {
        val target = directory(location, safListings)
        if (target !is AdbNode) return target
        return ProtectedTarget.connect(target, context.noBackupFilesDir, token, cache = temporaryCache)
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

    internal suspend fun canRenameSafSources(
        items: List<OperationSource>, listings: SafTransferListings = SafTransferListings()
    ): Boolean {
        val context = currentCoroutineContext()
        return items.all { item ->
            context.ensureActive()
            canRenameSafSource(item, listings)
        }
    }

    private fun canRenameSafSource(item: OperationSource, listings: SafTransferListings): Boolean {
        val node = source(item, safListings = listings) as? SafNode ?: return false
        if (node.capabilities().allows(Ability.RENAME)) return true
        return canCreateIn(item.parent) && node.capabilities().allows(Ability.DELETE)
    }

    internal suspend fun canStageMoveSources(
        sources: List<OperationSource>, destination: BrowserLocation? = null
    ): Boolean {
        if (sources.isEmpty()) return false
        return sources.groupBy { it.parent }.all { (parent, items) ->
            if (parent !is BrowserLocation.Saf ||
                destination != null && (destination !is BrowserLocation.Saf ||
                    destination.treeUri.toUri().authority != parent.treeUri.toUri().authority)
            ) return@all canRemoveSources(items)
            val coroutine = currentCoroutineContext()
            val folder = directory(parent) as SafNode
            folder.canRemoveChildren(items, coroutine::ensureActive,
                Document.FLAG_SUPPORTS_DELETE or Document.FLAG_SUPPORTS_MOVE)
        }
    }

    private fun safFileSystem(tree: Uri, rootId: String): DestinationFs {
        val volume = externalDocumentAddress(tree.authority, rootId)?.volume ?: return DestinationFs.UNKNOWN
        return try {
            val mounted = shared.mountedVolumes().singleOrNull {
                if (volume == "primary") it.primary else it.uuid.equals(volume, ignoreCase = true)
            } ?: return DestinationFs.UNKNOWN
            detectDestination(mounted)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: RuntimeException) {
            DestinationFs.UNKNOWN
        }
    }

    fun directory(location: BrowserLocation, safListings: SafTransferListings? = null): OperationNode {
        return when (location) {
            BrowserLocation.Home, BrowserLocation.Volumes -> throw IOException(appText(Msg.pc_select_a_destination_folder))
            is BrowserLocation.Archive -> throw IOException(appText(Msg.pc_archive_is_read_only))
            is BrowserLocation.Private -> localDirectory(context.filesDir.toPath(), location.segments, appPrivate = true) {}
            is BrowserLocation.Adb -> AdbNode.directory(location.parts, mode = location.mode)
            is BrowserLocation.Shared -> localDirectory(
                location.volume.root.toPath(), location.segments,
                if (location.volume.primary) "primary" else location.volume.uuid,
                sharedVolume = true,
                probe = safListings?.probe(location.volume.root.path) { detectDestination(location.volume) }
                    ?: lazy { detectDestination(location.volume) }
            ) { write ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    shared.requireDirectVolume(location.volume, write)
                } else {
                    shared.requireReadable(location.volume)
                    if (write && (directMeasure(DirectMetric.STATE) {
                            Environment.getExternalStorageState(location.volume.root)
                        } != Environment.MEDIA_MOUNTED ||
                        context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED)
                    ) throw SecurityException(appText(Msg.pc_storage_is_read_only_or_requires))
                }
            }
            is BrowserLocation.Saf -> {
                val tree = location.treeUri.toUri()
                if (tree.scheme != "content" || !DocumentsContract.isTreeUri(tree) ||
                    DocumentsContract.getTreeDocumentId(tree) != location.rootId
                ) throw SecurityException(appText(Msg.pc_invalid_saf_tree))
                val probe = safListings?.probe(location.treeUri) { safFileSystem(tree, location.rootId) }
                    ?: lazy { safFileSystem(tree, location.rootId) }
                var node = SafNode(tree, location.rootId, listings = safListings, probe = probe)
                for (folder in location.folders) {
                    node = node.listedChild(folder.id)?.takeIf { it.isDirectory }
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
        sharedVolume: Boolean = false,
        probe: Lazy<DestinationFs>? = null,
        check: (Boolean) -> Unit
    ): LocalOperationNode {
        check(false)
        val base = directMeasure(DirectMetric.REAL_PATH) { root.toRealPath() }
        val path = segments.fold(base) { parent, segment ->
            validateOperationName(segment)
            parent.resolve(segment)
        }
        return LocalOperationNode(base, path, check, volumeId, appPrivate = appPrivate, sharedVolume = sharedVolume, probe = probe).also {
            if (!it.isDirectory) throw IOException(appText(Msg.pc_folder_unavailable))
        }
    }

    private data class SafMetadata(val name: String, val mime: String, val flags: Int, val size: Long?, val modified: Long?)

    internal inner class SafNode(
        val tree: Uri, val id: String, val parentId: String? = null,
        private val listedForDeletion: Boolean = false,
        private val listings: SafTransferListings? = null,
        private val ancestors: List<String> = emptyList(),
        private val createdHere: Boolean = false,
        private val probe: Lazy<DestinationFs>? = null,
        val uri: Uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)
    ) : OperationNode {
        override val destinationFs get() = probe?.value ?: DestinationFs.UNKNOWN
        private fun child(childId: String, created: Boolean = false, returnedUri: Uri? = null) =
            SafNode(tree, childId, id, listings = listings, ancestors = ancestors + id,
                createdHere = created, probe = probe, uri = returnedUri ?: DocumentsContract.buildDocumentUriUsingTree(tree, childId))

        private fun listedChildrenIndex(): SafChildIndex =
            listings?.children(tree, id) { childEntries(id) } ?: SafChildIndex(childEntries(id))

        fun listedNames(): List<String> = listedChildrenIndex().names()

        fun listedChild(childId: String): SafNode? =
            if (listedChildrenIndex().containsId(childId)) child(childId) else null
        override val identity: Any get() = tree to id
        override val address get() = ObjectAddress(external = safAddress(tree, id),
            document = tree.authority to id, tree = tree.toString())
        override val name get() = metadata().name
        override val isDirectory get() = metadata().mime == DocumentsContract.Document.MIME_TYPE_DIR
        override val creationTime: Long? get() = null
        override val size get() = metadata().size
        override val lastModified get() = metadata().modified
        override fun propertyInfo(): PropertyInfo = metadata().let {
            PropertyInfo(it.mime == Document.MIME_TYPE_DIR, it.size, it.modified)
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

        fun canRemoveChildren(
            sources: List<OperationSource>, checkCancellation: () -> Unit, flags: Int = Document.FLAG_SUPPORTS_DELETE
        ): Boolean {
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
                        cursor.getString(1) != expected.item.name || cursor.getInt(2) and flags == 0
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
            return childEntries(id).keys.map { child(it) }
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
            return matches.keys.singleOrNull()?.let { child(it) }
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
                    val info = node.propertyInfoOrSkip(onSkipped) ?: continue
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
                    if (child == id || child == treeRoot || !seen.add(child)) {
                        throw IOException(appText(Msg.pc_invalid_saf_tree_structure))
                    }
                    val type = if (typeColumn >= 0) it.getString(typeColumn) else null
                    if (type == Document.MIME_TYPE_DIR) {
                        directories.add(child)
                    } else if (type != null && sizeColumn >= 0) {
                        visit(null, PropertyInfo(false, it.getLongOrNull(sizeColumn)?.takeIf { it >= 0 }))
                    } else {
                        val node = SafNode(tree, child, id)
                        val info = node.propertyInfoOrSkip(onSkipped) ?: continue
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

        private fun propertyInfoOrSkip(onSkipped: () -> Unit): PropertyInfo? = try {
            propertyInfo()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            onSkipped()
            null
        }

        private fun checkParent() {
            val parent = parentId ?: return
            val path = try {
                DocumentsContract.findDocumentPath(resolver, uri)?.path
            } catch (_: UnsupportedOperationException) {
                null
            }
            if (path?.lastOrNull() == id && path.getOrNull(path.lastIndex - 1) == parent) return
            if (id !in childEntries(parent)) throw IOException(appText(Msg.pc_document_moved_or_deleted))
        }

        fun readUri(): Uri {
            permission(false)
            checkParent()
            openRead().close()
            return uri
        }

        override fun openRead(): InputStream {
            permission(false)
            return resolver.openInputStream(uri) ?: throw IOException(appText(Msg.pc_cannot_read_document))
        }

        override fun openWrite(): OutputStream {
            permission(true)
            // createDocument establishes the parent of its returned document.
            if (!createdHere) checkParent()
            if (!capabilities().allows(Ability.WRITE)) throw IOException(appText(Msg.pc_saf_provider_does_not_allow_writing))
            return resolver.openOutputStream(uri, "w") ?: throw IOException(appText(Msg.pc_cannot_write_document))
        }

        override fun syncMoveFile(output: OutputStream): Boolean {
            val stream = output as? FileOutputStream ?: return false
            try {
                Os.fsync(stream.fd)
                return true
            } catch (error: ErrnoException) {
                // Pipe-backed documents cannot be forced. Never downgrade EIO, ENOSPC or revoked access.
                if (error.errno == OsConstants.EINVAL || error.errno == OsConstants.EOPNOTSUPP ||
                    error.errno == OsConstants.ENOSYS) return false
                throw IOException(appText(Msg.pc_move_sync_failed), error)
            }
        }

        override fun create(name: String, directory: Boolean): OperationNode {
            validateOperationName(name)
            destinationFs.checkName(name)
            permission(true)
            if (!createdHere) checkParent()
            if (!capabilities().allows(Ability.CREATE_DIRECTORY)) {
                throw IOException(appText(Msg.pc_saf_provider_does_not_allow_creation))
            }
            val before = listedChildrenIndex()
            if (before.containsName(name, destinationFs)) throw FileAlreadyExistsException(name)
            val mime = if (directory) DocumentsContract.Document.MIME_TYPE_DIR
            else MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
                ?: "application/octet-stream"
            val created = DocumentsContract.createDocument(resolver, uri, mime, name)
                ?: throw IOException(appText(Msg.pc_could_not_create_document))
            val child = returnedChild(created)
            if (before.containsId(child.id)) {
                throw IOException(appText(Msg.pc_provider_returned_an_existing_or_unrelated))
            }
            child.checkParent()
            val metadata = child.metadata()
            if (metadata.name != name || (metadata.mime == Document.MIME_TYPE_DIR) != directory) {
                val occupied = childEntries(id).any { (otherId, otherName) ->
                    otherId != child.id && otherName.equals(name, ignoreCase = metadata.name != name)
                }
                child.deleteEmpty()
                if (occupied) throw FileAlreadyExistsException(name)
                throw IOException(appText(Msg.pc_provider_changed_the_new_document_name))
            }
            before.add(child.id, name)
            return child
        }

        private fun returnedChild(result: Uri, created: Boolean = true): SafNode {
            val childId = DocumentsContract.getDocumentId(result)
            if (result.authority != tree.authority || childId == id || childId in ancestors ||
                childId == DocumentsContract.getTreeDocumentId(tree)
            ) throw IOException(appText(Msg.pc_provider_returned_an_existing_or_unrelated))
            // Use the returned document ID under the destination grant if the provider returned a bare URI
            // or a URI scoped to the source tree.
            val accessUri = result.takeIf {
                DocumentsContract.isTreeUri(it) &&
                    DocumentsContract.getTreeDocumentId(it) == DocumentsContract.getTreeDocumentId(tree)
            }
            return child(childId, created, accessUri)
        }

        suspend fun tryRename(parent: SafNode, name: String): SafNode? {
            val current = metadata()
            if (current.flags and Document.FLAG_SUPPORTS_RENAME == 0) return null
            permission(true)
            if (parent.tree != tree || parent.id != parentId || id == DocumentsContract.getTreeDocumentId(tree))
                throw SecurityException(appText(Msg.pc_invalid_saf_tree))
            val entries = parent.childEntries(parent.id)
            if (entries[id] != current.name) throw IOException(appText(Msg.pc_document_moved_or_deleted))
            if (entries.any { (otherId, otherName) -> otherId != id && otherName.equals(name, ignoreCase = true) })
                throw FileAlreadyExistsException(name)
            currentCoroutineContext().ensureActive()
            if (current.name == name) return this
            if (!current.name.equals(name, ignoreCase = true)) return renameDocument(parent, name, current.mime)

            // Some providers choose a suffixed name if the old spelling still occupies the target.
            val temporaryName = "PocketCommander-${UUID.randomUUID()}"
            val temporary = renameDocument(parent, temporaryName, current.mime)
            return try {
                temporary.renameDocument(parent, name, current.mime)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                throw IOException(appText(Msg.pc_could_not_finish_changing_case_check, temporaryName,
                    workerError(error.message.orEmpty())), error)
            }
        }

        private fun renameDocument(parent: SafNode, name: String, mime: String): SafNode {
            val result = DocumentsContract.renameDocument(resolver, uri, name)
                ?: throw IOException(appText(Msg.pc_saf_rename_failed))
            parent.listings?.invalidate(parent.tree, parent.id)
            return parent.returnedChild(result, created = false).also { it.checkSystemResult(name, mime) }
        }

        suspend fun tryMove(destination: SafNode, name: String): SafNode? {
            if (tree.authority != destination.tree.authority || parentId == null || parentId == destination.id)
                return null
            val current = metadata()
            if (current.flags and Document.FLAG_SUPPORTS_MOVE == 0 || current.name != name) return null
            // Cross-volume provider moves bypass capture and its per-file checks.
            // Keep the fast path for renames within a single confirmed volume.
            if (destination.destinationFs != DestinationFs.UNKNOWN) {
                val volume = destination.address.external?.volume ?: return null
                if (address.external?.volume != volume) return null
            }
            if (id == DocumentsContract.getTreeDocumentId(tree) || id == destination.id || id in destination.ancestors)
                throw IOException(appText(Msg.pc_destination_is_inside_the_source_folder))
            permission(true)
            checkParent()
            destination.permission(true)
            val target = destination.metadata()
            if (target.mime != Document.MIME_TYPE_DIR || target.flags and Document.FLAG_DIR_SUPPORTS_CREATE == 0)
                return null
            val entries = destination.listedChildrenIndex()
            if (entries.hasNameIgnoringCase(name)) return null
            currentCoroutineContext().ensureActive()
            val sourceParent = DocumentsContract.buildDocumentUriUsingTree(tree, parentId)
            val result = DocumentsContract.moveDocument(resolver, uri, sourceParent, destination.uri)
                ?: throw IOException(appText(Msg.pc_saf_move_failed))
            listings?.removed(tree, parentId, id)
            val moved = destination.returnedChild(result, created = false)
            if (entries.containsId(moved.id))
                throw IOException(appText(Msg.pc_provider_returned_an_existing_or_unrelated))
            moved.checkSystemResult(name, current.mime)
            entries.add(moved.id, name)
            return moved
        }

        private fun checkSystemResult(name: String, mime: String) {
            checkParent()
            val actual = metadata()
            if (actual.name != name || (actual.mime == Document.MIME_TYPE_DIR) != (mime == Document.MIME_TYPE_DIR))
                throw IOException(appText(Msg.pc_provider_changed_the_new_document_name))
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
            parentId?.let { listings?.removed(tree, it, id) }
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
    private val appPrivate: Boolean = false,
    private val sharedVolume: Boolean = volumeId != null,
    initialAttributes: BasicFileAttributes? = null,
    private val probe: Lazy<DestinationFs>? = null
) : OperationNode {
    override val destinationFs get() = probe?.value ?: DestinationFs.UNKNOWN
    private companion object {
        val privateNamespace = Any()
    }

    private inline fun <T> mutateNamespace(action: () -> T): T =
        if (appPrivate) synchronized(privateNamespace, action) else action()

    internal suspend fun tryDirectMove(
        destination: LocalOperationNode,
        name: String,
        move: (Path, Path) -> Unit = { from, to -> Files.move(from, to) }
    ): LocalOperationNode? {
        val samePrivateRoot = appPrivate && destination.appPrivate
        val sameSharedVolume = sharedVolume && destination.sharedVolume &&
            volumeId.equals(destination.volumeId, ignoreCase = true)
        if ((!samePrivateRoot && !sameSharedVolume) || root != destination.root ||
            stagedArchive || destination.stagedArchive
        ) return null
        validateOperationName(name)
        val coroutine = currentCoroutineContext()
        return mutateNamespace {
            checkDeletion()
            requireSeparate(destination)
            if (!destination.checked(true).isDirectory || !Files.isWritable(destination.path))
                throw AccessDeniedException(destination.path.toString())
            val target = destination.path.resolve(name)
            if (target.parent != destination.path) throw IOException(appText(Msg.pc_invalid_file_name))
            if (entryExists(target)) return null
            val before = checked(true)
            // Files.move may copy across filesystems. Select verified transfer first there.
            // Android blocks getFileStore for apps. Compare device ids without enumerating mounts.
            val sameDevice = if ("unix" in path.fileSystem.supportedFileAttributeViews()) {
                Files.getAttribute(path, "unix:dev", NOFOLLOW_LINKS) ==
                    Files.getAttribute(destination.path, "unix:dev", NOFOLLOW_LINKS)
            } else {
                Files.getFileStore(path) == Files.getFileStore(destination.path)
            }
            if (!sameDevice) return null
            coroutine.ensureActive()
            move(path, target)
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

    private fun at(candidate: Path, attributes: BasicFileAttributes? = null) =
        LocalOperationNode(root, candidate, access, volumeId, appPrivate = appPrivate,
            sharedVolume = sharedVolume, initialAttributes = attributes, probe = probe)
    val segments: List<String> get() = if (path == root) emptyList() else root.relativize(path).map { it.toString() }
    override val name: String get() = path.fileName.toString()
    private val key = (initialAttributes ?: attributes(false)).fileKey()
    private var hostReplacementBirth: FileTime? = null
    override val identity: Any get() = path
    override val address get() = ObjectAddress(local = path, appPrivate = appPrivate,
        isolatedArchiveSource = stagedArchive, external = volumeId?.let {
        ExternalAddress(it.lowercase(), segments.map(String::lowercase))
    })

    override fun capabilities(): ProviderAccess = capabilities(checked(false))

    private fun capabilities(attrs: BasicFileAttributes): ProviderAccess {
        val writable = try {
            directMeasure(DirectMetric.ACCESS) { access(true) }
            true
        } catch (_: SecurityException) {
            false
        } catch (_: AccessDeniedException) {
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
    override val creationTime get() = creationTime(checked(false))
    private fun creationTime(attrs: BasicFileAttributes): Long? =
        // Android's Unix attributes fall back to mtime when birth time is unavailable.
        attrs.creationTime().takeIf { it.toMillis() > 0 && it != attrs.lastModifiedTime() }?.toMillis()
    override val size get() = checked(false).takeIf { it.isRegularFile }?.size()
    override val lastModified get() = checked(false).lastModifiedTime().toMillis().takeIf { it > 0 }
    val listingModified get(): Long? {
        checked(false)
        // Match the source listing, which uses File.lastModified rather than NIO timestamps.
        return path.toFile().lastModified().takeIf { it > 0 }
    }

    private fun attributes(write: Boolean, candidate: Path = path): BasicFileAttributes {
        directMeasure(DirectMetric.ACCESS) { access(write) }
        directMeasure(DirectMetric.PATH) {
            if (!candidate.startsWith(root) || directMeasure(DirectMetric.REAL_PATH) { root.toRealPath() } != root)
                throw SecurityException(appText(Msg.pc_path_outside_allowed_root))
            var parent = root
            for (segment in root.relativize(candidate)) {
                parent = parent.resolve(segment)
                if (parent != candidate && Files.isSymbolicLink(parent)) throw SecurityException(appText(Msg.pc_symbolic_links_are_not_supported))
            }
        }
        return directMeasure(DirectMetric.ATTRS) { readAttributes(candidate) }
    }

    private fun readAttributes(candidate: Path): BasicFileAttributes =
        Files.readAttributes(candidate, BasicFileAttributes::class.java, NOFOLLOW_LINKS).also {
            if (it.isSymbolicLink) throw SecurityException(appText(Msg.pc_symbolic_links_are_not_supported))
            if (!it.isDirectory && !it.isRegularFile) throw IOException(appText(Msg.pc_unsupported_item_type))
        }

    private fun checked(write: Boolean): BasicFileAttributes = attributes(write).also {
        if (key != null && it.fileKey() != key) throw IOException(appText(Msg.pc_item_was_replaced))
        if (Build.VERSION.SDK_INT == 0 && hostReplacementBirth?.let { birth -> birth != it.creationTime() } == true)
            throw IOException(appText(Msg.pc_item_was_replaced))
    }

    override fun children(): List<OperationNode> = listChildren()

    suspend fun visitLocalChildren(write: Boolean, visit: suspend (LocalOperationNode, BasicFileAttributes) -> Unit) {
        val coroutine = currentCoroutineContext()
        if (!checked(write).isDirectory) throw IOException(appText(Msg.pc_item_is_not_a_folder))
        Files.newDirectoryStream(path).use { entries ->
            val iterator = entries.iterator()
            if (write && iterator.hasNext() && !Files.isWritable(path))
                throw SecurityException(appText(Msg.pc_no_permission_to_modify_folder))
            while (iterator.hasNext()) {
                coroutine.ensureActive()
                val child = iterator.next()
                val attrs = readAttributes(child)
                visit(at(child, attrs), attrs)
            }
        }
        checked(write)
    }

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
        details(it)
    }

    private fun details(attrs: BasicFileAttributes): PropertyInfo =
        PropertyInfo(attrs.isDirectory, attrs.size().takeIf { attrs.isRegularFile },
            attrs.lastModifiedTime().toMillis().takeIf { it > 0 }, creationTime(attrs))

    override suspend fun visitPropertyChildren(
        onSkipped: () -> Unit, visit: suspend (OperationNode?, PropertyInfo) -> Unit
    ) {
        val coroutine = currentCoroutineContext()
        if (!checked(false).isDirectory) throw IOException(appText(Msg.pc_item_is_not_a_folder))
        Files.newDirectoryStream(path).use { entries ->
            for (child in entries) {
                coroutine.ensureActive()
                val attrs = try {
                    readAttributes(child)
                } catch (_: IOException) {
                    onSkipped()
                    continue
                } catch (_: SecurityException) {
                    onSkipped()
                    continue
                }
                visit(if (attrs.isDirectory) at(child, attrs) else null,
                    PropertyInfo(attrs.isDirectory, attrs.size().takeIf { attrs.isRegularFile }))
            }
        }
        checked(false)
    }

    private fun listChildren(checkCancellation: () -> Unit = {}): List<OperationNode> {
        if (!isDirectory) throw IOException(appText(Msg.pc_item_is_not_a_folder))
        return Files.newDirectoryStream(path).use { entries ->
            entries.map { child ->
                checkCancellation()
                at(child, readAttributes(child))
            }.also { checked(false) }
        }
    }

    override fun setLastModified(value: Long): Boolean {
        checked(true)
        val view = Files.getFileAttributeView(path, BasicFileAttributeView::class.java, NOFOLLOW_LINKS) ?: return false
        view.setTimes(FileTime.fromMillis(value), null, null)
        return true
    }

    internal fun publishAs(parent: LocalOperationNode, finalName: String): LocalOperationNode = mutateNamespace {
        validateOperationName(finalName)
        parent.destinationFs.checkName(finalName)
        require(path.parent == parent.path && parent.checked(true).isDirectory)
        val before = checked(true)
        require(before.isRegularFile)
        val target = parent.path.resolve(finalName)
        if (java.io.File.separatorChar != '/') {
            // Windows JVM regression tests use the host no-replace implementation.
            Files.move(path, target)
        } else {
            publishExclusive(path.toString(), target.toString(), parent::syncMoveDirectory) { candidate ->
                val now = readAttributes(java.nio.file.Paths.get(candidate))
                if (now.fileKey() != before.fileKey() || !now.isRegularFile)
                    throw IOException(appText(Msg.pc_item_was_replaced))
            }
        }
        parent.at(target).also {
            if (it.key != before.fileKey()) throw IOException(appText(Msg.pc_item_was_replaced))
        }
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
        val attrs = checked(false)
        if (!capabilities(attrs).allows(Ability.SAFE_REPLACE) ||
            source.address.relation(address) != Relation.DISTINCT) return null
        val expected = replacementStamp(attrs)
        return SafeReplacement { prepared ->
            directMeasure(DirectMetric.SEPARATE) { source.requireSeparate(this) }
            replaceWith(prepared as? LocalOperationNode ?: throw IOException(appText(Msg.pc_unknown_copy_type)), expected)
        }
    }

    private fun replacementStamp(attrs: BasicFileAttributes): ReplacementStamp =
        attrs.let { ReplacementStamp(it.size(), it.lastModifiedTime(), it.creationTime()) }

    private fun replaceWith(prepared: LocalOperationNode, expected: ReplacementStamp): OperationNode = mutateNamespace {
        val directory = prepareDeletion()
        if (prepared.path.parent != path.parent || !prepared.checked(true).isRegularFile ||
            directory || replacementStamp(checked(false)) != expected
        ) throw IOException(appText(Msg.pc_destination_item_changed))
        directMeasure(DirectMetric.RENAME) { Files.move(prepared.path, path, ATOMIC_MOVE, REPLACE_EXISTING) }
        directMeasure(DirectMetric.AFTER_RENAME) { at(path) }
    }

    override fun openRead(): InputStream {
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

    override fun openWrite(): OutputStream {
        checked(true)
        return DirectOutput(FileChannel.open(path, StandardOpenOption.WRITE, NOFOLLOW_LINKS))
    }

    // Only for sequential replacement. Android FileChannel has no public descriptor for fstat.
    fun createReplacement(name: String): Pair<LocalOperationNode, OutputStream> = mutateNamespace {
        directMeasure(DirectMetric.NAME) {
            validateOperationName(name)
            destinationFs.checkName(name)
        }
        checked(true)
        val child = directMeasure(DirectMetric.PATH) { path.resolve(name) }
        val output = directMeasure(DirectMetric.CREATE_FILE) {
            if (Build.VERSION.SDK_INT == 0) {
                // Host JVM tests cannot use android.system.Os.
                DirectOutput(FileChannel.open(child, StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE, NOFOLLOW_LINKS), temporary = true)
            } else {
                val cloexec = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) OsConstants.O_CLOEXEC else 0
                val flags = OsConstants.O_WRONLY or OsConstants.O_CREAT or OsConstants.O_EXCL or
                    OsConstants.O_NOFOLLOW or cloexec
                val fd = Os.open(child.toString(), flags, 438) // 0666, filtered by umask as in Files.createFile
                try {
                    DirectOutput(FileOutputStream(fd).channel, temporary = true, descriptor = fd)
                } catch (failure: Throwable) {
                    try { Os.close(fd) } catch (close: Exception) { failure.addSuppressed(close) }
                    throw failure
                }
            }
        }
        try {
            countTemporaryOpen()
            val node = at(child)
            if (node.key == null) {
                // Windows host tests have no fileKey. Android must never use this fallback.
                if (Build.VERSION.SDK_INT != 0) throw IOException(appText(Msg.pc_item_was_replaced))
                node.hostReplacementBirth = node.checked(false).creationTime()
            }
            output.descriptor?.let { fd ->
                directMeasure(DirectMetric.ATTRS) {
                    val opened = Os.fstat(fd)
                    val current = Os.lstat(child.toString())
                    if (!OsConstants.S_ISREG(opened.st_mode) || opened.st_dev != current.st_dev ||
                        opened.st_ino != current.st_ino) throw IOException(appText(Msg.pc_item_was_replaced))
                }
            }
            node to output
        } catch (failure: Throwable) {
            // No proven path ownership yet. Never unlink an unverified directory entry.
            try { output.close() } catch (close: Exception) { failure.addSuppressed(close) }
            throw failure
        }
    }

    fun checkReplacementWriter(output: OutputStream): OutputStream {
        if (!checked(true).isRegularFile) throw IOException(appText(Msg.pc_item_was_replaced))
        return output
    }

    private class DirectOutput(
        val channel: FileChannel,
        private val temporary: Boolean = false,
        val descriptor: java.io.FileDescriptor? = null
    ) : OutputStream() {
        private val stream = Channels.newOutputStream(channel)
        override fun write(b: Int) = stream.write(b)
        override fun write(b: ByteArray, off: Int, len: Int) = stream.write(b, off, len)
        private var closed = false
        override fun close() {
            if (!temporary) return stream.close()
            if (closed) return
            closed = true
            directMeasure(DirectMetric.TEMP_CLOSE) {
                // Android FileOutputStream(fd) borrows fd. The creator must close it exactly once.
                try { stream.close() } finally { descriptor?.let { Os.close(it) } }
            }
        }
    }

    override fun syncMoveFile(output: OutputStream): Boolean {
        try {
            (output as DirectOutput).channel.force(true)
            return true
        } catch (error: IOException) {
            throw IOException(appText(Msg.pc_move_sync_failed), error)
        }
    }

    override fun syncMoveDirectory() {
        if (!checked(true).isDirectory) throw IOException(appText(Msg.pc_destination_item_changed))
        // Host JVM tests cannot use Android system calls.
        if (Build.VERSION.SDK_INT == 0) return
        try {
            val fd = Os.open(path.toString(), OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK, 0)
            try {
                val opened = Os.fstat(fd)
                val current = Os.lstat(path.toString())
                if (!OsConstants.S_ISDIR(opened.st_mode) || opened.st_dev != current.st_dev ||
                    opened.st_ino != current.st_ino) throw IOException(appText(Msg.pc_destination_item_changed))
                Os.fsync(fd)
            } finally {
                Os.close(fd)
            }
        } catch (error: ErrnoException) {
            throw IOException(appText(Msg.pc_move_sync_failed), error)
        }
    }

    fun canRemove(): Boolean {
        checked(true)
        return path != root && Files.isWritable(path.parent)
    }

    override fun create(name: String, directory: Boolean): OperationNode = mutateNamespace {
        directMeasure(DirectMetric.NAME) {
            validateOperationName(name)
            destinationFs.checkName(name)
        }
        checked(true)
        val child = directMeasure(DirectMetric.PATH) { path.resolve(name) }
        if (directory) Files.createDirectory(child) else directMeasure(DirectMetric.CREATE_FILE) { Files.createFile(child) }
        at(child)
    }

    override fun checkDeletion() { prepareDeletion() }

    override fun prepareDeletion(): Boolean {
        val directory = checked(true).isDirectory
        if (path == root) throw SecurityException(appText(Msg.pc_storage_root_is_protected))
        if (!directMeasure(DirectMetric.ATTRS) { Files.isWritable(path.parent) }) throw SecurityException(appText(Msg.pc_no_permission_to_modify_folder))
        return directory
    }

    override fun deleteEmpty(): Unit = mutateNamespace {
        checkDeletion()
        Files.delete(path)
    }
}

internal suspend fun <T> OperationCache.withNewArchive(level: Compression,
    name: String, sources: List<OperationNode>, observer: OperationObserver, onVerify: () -> Unit,
    use: suspend (OperationNode) -> T
): T {
    validateOperationName(name)
    checkedZipPath(name)
    return create().use { stage ->
        val root = stage.directory.toPath().toRealPath()
        val file = root.resolve(name)
        var failed: Exception? = null
        try {
            val format = requireNotNull(archiveFormat(name))
            format.create(file.toFile(), sources, observer, level)
            onVerify()
            ZipArchive.verify(file.toFile(), observer, format)
            use(LocalOperationNode(root, file, stagedArchive = true))
        } catch (error: Exception) {
            failed = error
            throw error
        } finally {
            observer.cleanupStarted()
            try {
                Files.deleteIfExists(file)
            } catch (cleanup: IOException) {
                if (failed == null) throw cleanup
                failed.addSuppressed(cleanup)
            }
        }
    }
}
