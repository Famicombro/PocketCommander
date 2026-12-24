package com.famicombro.pocketcommander.filesystem

import com.famicombro.pocketcommander.R.string as Msg
import com.famicombro.pocketcommander.appText
import com.famicombro.pocketcommander.workerError

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.channels.Channel
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.FileAlreadyExistsException
import java.security.MessageDigest
import java.util.UUID

internal interface OperationNode {
    val destinationFs: DestinationFs get() = DestinationFs.UNKNOWN
    val address: ObjectAddress
    fun capabilities(): ProviderAccess? = null // Virtual archive entries are read-only.
    fun prepareReplacement(source: OperationNode): SafeReplacement? = null
    val name: String
    val isDirectory: Boolean
    val identity: Any
    val creationTime: Long?
    val lastModified: Long?
    val size: Long?
    fun children(): List<OperationNode>
    fun propertyInfo(): PropertyInfo = if (isDirectory) PropertyInfo(true) else PropertyInfo(false, size)
    suspend fun visitPropertyChildren(
        onSkipped: () -> Unit, visit: suspend (OperationNode?, PropertyInfo) -> Unit
    ) {
        for (child in children()) {
            currentCoroutineContext().ensureActive()
            val info = try {
                child.propertyInfo()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                onSkipped()
                continue
            }
            visit(child, info)
        }
    }
    fun openRead(): InputStream
    fun openWrite(): OutputStream
    // False means the provider cannot sync. A failed write or sync must throw.
    fun syncMoveFile(output: OutputStream): Boolean = throw IOException(appText(Msg.pc_move_sync_failed))
    fun syncMoveDirectory() {}
    fun create(name: String, directory: Boolean): OperationNode
    fun namedChild(name: String): OperationNode? = children().singleOrNull { it.name == name }
    fun checkDeletion()
    fun prepareDeletion(): Boolean {
        checkDeletion()
        return isDirectory
    }
    suspend fun visitDeletionChildren(visit: suspend (OperationNode) -> Unit) {
        for (child in children()) visit(child)
    }
    fun deleteEmpty()
    fun setLastModified(value: Long): Boolean = false
}

internal data class PropertyInfo(val directory: Boolean, val size: Long? = null,
    val modified: Long? = null, val created: Long? = null)

internal data class FileProperties(
    val size: Long,
    val files: Long,
    val folders: Long,
    val incomplete: Boolean,
    val modified: Long?,
    val created: Long?
)
internal data class OperationFailure(val item: String, val reason: String)

internal enum class ConflictChoice { REPLACE, MERGE, KEEP_BOTH, SKIP, CANCEL }

internal data class ConflictItem(
    val name: String, val isDirectory: Boolean, val size: Long?, val modified: Long?
)

internal data class TransferConflict(
    val source: ConflictItem, val existing: ConflictItem, val canReplace: Boolean,
    val sameObject: Boolean = false, val canMerge: Boolean = false,
    val sourceFolders: List<String> = emptyList(), val destinationFolders: List<String> = emptyList()
)

private val copySuffix = Regex("(?: \\([1-9][0-9]*\\))+$")

internal data class TransferOptions(
    val move: Boolean = false,
    val sameParent: Boolean = false,
    val targetName: String? = null,
    val reportTreeTotals: Boolean = false,
    val verifyZipDestination: Boolean = true,
    val keepCompletedOnCancel: Boolean = false,
    val parallelDirect: Boolean = true,
    val parallelZip: Boolean = false
)

internal class FileOperations(
    session: PublicationSession? = null,
    private val timings: ReplacementTimings? = null
) {
    private val publication by lazy { session ?: PublicationPrompts.journal?.let { PublicationSession(it) } }
    private suspend fun newTarget(parent: OperationNode, name: String, directory: Boolean, move: Boolean, merging: Boolean = false): OperationNode =
        if (directory || publication == null) parent.create(name, directory)
        else requireNotNull(publication).create(parent, listOf(name), move, merging = merging).single()

    private fun rollbackCreated(node: OperationNode) {
        if (publication != null) requireNotNull(publication).rollback(node)
        else if (node is ProtectedTarget) node.cleanup() else node.deleteEmpty()
    }

    private suspend fun publishTree(tree: Tree) {
        val session = publication ?: return
        currentCoroutineContext().ensureActive()
        if (tree.directory) tree.children.forEach { publishTree(it) }
        else tree.node = session.commit(tree.node)
    }
    suspend fun properties(items: List<OperationNode>): FileProperties = withContext(Dispatchers.IO) {
        var bytes = 0L
        var files = 0L
        var folders = 0L
        var incomplete = false
        val single = items.singleOrNull()
        var singleDetails: PropertyInfo? = null
        suspend fun count(node: OperationNode?, depth: Int, parents: MutableSet<Any>, info: PropertyInfo? = null) {
            try {
                currentCoroutineContext().ensureActive()
                if (depth > 128) throw IOException(appText(Msg.pc_folder_nesting_too_deep))
                val metadata = info ?: requireNotNull(node).propertyInfo()
                if (depth == 0 && single is LocalOperationNode) singleDetails = metadata
                if (metadata.directory) {
                    val directory = requireNotNull(node)
                    val identity = directory.identity
                    if (!parents.add(identity)) throw IOException(appText(Msg.pc_cycle_detected))
                    if (depth > 0) folders++
                    try {
                        directory.visitPropertyChildren({ incomplete = true }) { child, details ->
                            count(child, depth + 1, parents, details)
                        }
                    } finally {
                        parents.remove(identity)
                    }
                } else {
                    files++
                    val size = metadata.size
                    if (size == null) incomplete = true else bytes = Math.addExact(bytes, size)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                incomplete = true
            }
        }
        val parents = hashSetOf<Any>()
        items.forEach { count(it, 0, parents) }
        currentCoroutineContext().ensureActive()
        FileProperties(bytes, files, folders, incomplete,
            if (single is LocalOperationNode) singleDetails?.modified else optionalTimestamp { single?.lastModified },
            if (single is LocalOperationNode) singleDetails?.created else optionalTimestamp { single?.creationTime })
    }

    suspend fun copy(
        source: OperationNode,
        destination: OperationNode,
        options: TransferOptions = TransferOptions(),
        onCompleted: (OperationNode) -> Unit = {},
        onConflict: (suspend (TransferConflict) -> ConflictChoice)? = null,
        directoryIdentity: (OperationNode) -> Any = { it.identity },
        onMergedEntry: () -> Unit = {},
        canReplaceTarget: (OperationNode) -> Boolean = { true },
        observer: OperationObserver? = null,
        onBytes: (Int) -> Unit = {}
    ) = withContext(Dispatchers.IO) {
        val move = options.move
        val targetName = options.targetName
        if (destination is AdbNode) throw SecurityException(appText(Msg.pc_read_only))
        if (move && source is AdbNode) source.requireRemovalPermit()
        if (destination is ProtectedTarget) {
            if (source is AdbNode) {
                checkWriteDirectory(source.mode, source.parts.dropLast(1))
                val origin = requireNotNull(source.address.external)
                val folder = requireNotNull(destination.address.external)
                val output = folder.copy(parts = folder.parts + (targetName ?: source.name).lowercase())
                if (output.containsChild(origin) || output == origin && move)
                    throw IOException(appText(Msg.pc_destination_overlaps_source))
            } else if (source is ProtectedTarget || source.address.rootSource ||
                source.address.protectedAdb || !source.address.appPrivate && source.address.external == null ||
                source.address.external?.parts?.firstOrNull() == "android")
                throw SecurityException(appText(Msg.pc_only_copying_from_a_regular_folder))
            destination.checkLive()
        }
        if (move && options.sameParent) throw IOException(appText(Msg.pc_item_is_already_in_the_destination))
        val fs = destination.destinationFs
        if (fs != DestinationFs.UNKNOWN) {
            fs.checkName(targetName ?: source.name)
            // A provider move may bypass the regular copy snapshot.
            if (move && fs == DestinationFs.FAT32 && !source.isDirectory) fs.checkSize(source.size)
        }
        val allowSystemMove = move && publication?.preserveSources != true
        if (allowSystemMove && source is LocalOperationNode && destination is LocalOperationNode) {
            val moved = source.tryDirectMove(destination, targetName ?: source.name)
            if (moved != null) {
                return@withContext completeSystemMove(moved, onCompleted, observer)
            }
        }
        source.requireSeparate(destination)
        if (allowSystemMove && source is OperationStorage.SafNode && destination is OperationStorage.SafNode) {
            val moved = source.tryMove(destination, targetName ?: source.name)
            if (moved != null) {
                return@withContext completeSystemMove(moved, onCompleted, observer)
            }
        }
        observer?.preparing()
        val snapshot = captureForOperation(source, observer.takeIf { options.reportTreeTotals }, fs)
        val destinationDocument = destination.address.document
        if (snapshot.directory && destinationDocument != null &&
            destinationDocument in directoryIdentities(snapshot) { it.address.document ?: it.identity }
        ) throw IOException(appText(Msg.pc_destination_is_inside_the_source_folder))
        val transfer = Transfer(
            options, onConflict, directoryIdentity, onMergedEntry, canReplaceTarget, observer, onBytes
        )
        try {
            val skipped = copyEntry(snapshot, destination, transfer, onCompleted)
            // Finish all siblings in a merge before reporting a retained source to the caller.
            if (transfer.compatibilityCopy) throw IOException(appText(Msg.pc_compatibility_copy_saved))
            skipped
        } finally { publication?.finish() }
    }

    /** Returns false when remaining entries require normal sequential conflict handling. */
    suspend fun copyDirectFiles(
        sources: List<OperationNode>, destination: LocalOperationNode,
        observer: OperationObserver, options: TransferOptions = TransferOptions(),
        onTimestampsSkipped: (Int) -> Unit = {}, onCompleted: (Int) -> Unit
    ): Boolean = withContext(Dispatchers.IO) {
        if (sources.size < 2 || !destination.address.isOrdinaryFileStorage()) return@withContext false
        val zip = options.parallelZip && sources.all { it.hasImmutableZipSnapshot() }
        if (!zip && sources.any { it !is LocalOperationNode }) return@withContext false
        observer.preparing()
        val fs = destination.destinationFs
        val names = HashSet<String>()
        for (source in sources) {
            currentCoroutineContext().ensureActive()
            if (fs != DestinationFs.UNKNOWN) fs.checkName(source.name)
            if ((!zip && !source.address.isOrdinaryFileStorage()) || source.isDirectory ||
                !names.add(source.name.lowercase()) || destination.namedChild(source.name) != null)
                return@withContext false
            source.requireSeparate(destination)
        }
        val snapshots = sources.map { captureForOperation(it, null, fs) }
        if (snapshots.any { it.directory }) return@withContext false
        val bytes = snapshots.fold(0L as Long?) { sum, entry ->
            sum?.let { total -> entry.bytes?.takeIf { it <= Long.MAX_VALUE - total }?.plus(total) }
        }
        val folder = destination.path.toFile()
        if (bytes != null && bytes > 0 && bytes > folder.usableSpace && folder.totalSpace > 0)
            throw IOException(appText(Msg.pc_not_enough_space))
        val transfer = Transfer(options, null, { it.identity }, {}, { true }, observer, {})
        val created = mutableListOf<OperationNode>()
        val retained = RetainedFiles()
        var conflictEncountered = false
        observer.copyingStarted(snapshots.size.toLong(), bytes)
        try {
            coroutineScope {
                data class Task(val index: Int, val target: OperationNode)
                val tasks = Channel<Task>(2)
                repeat(2) {
                    launch {
                        val worker = WorkerBuffer()
                        try {
                            for (task in tasks) {
                                val result = copyTree(snapshots[task.index], task.target, created, transfer, worker,
                                    verifyAsWritten = zip && options.verifyZipDestination, standardCopy = !zip)
                                if (publication?.pending(task.target) == true) publishTree(result)
                                val skipped = restoreModifiedTimes(result)
                                retained.keep(task.target, emptyList())
                                synchronized(transfer.callbackLock) {
                                    onTimestampsSkipped(skipped)
                                    onCompleted(task.index)
                                }
                            }
                        } catch (error: CancellationException) {
                            this@coroutineScope.cancel(error)
                            throw error
                        }
                    }
                }
                try {
                    for (start in snapshots.indices step (if (publication == null) 1 else PUBLICATION_BATCH)) {
                        currentCoroutineContext().ensureActive()
                        val batch = snapshots.subList(start, minOf(start + (if (publication == null) 1 else PUBLICATION_BATCH), snapshots.size))
                        val targets = try {
                            publication?.create(destination, batch.map { it.node.name }, false, prechecked = true)
                                ?: listOf(destination.create(batch.first().node.name, false))
                        } catch (_: FileAlreadyExistsException) {
                            conflictEncountered = true
                            break
                        }
                        created.addAll(targets)
                        targets.forEachIndexed { offset, target ->
                            try { batch[offset].node.requireSeparate(target) } catch (e: Exception) {
                                created.remove(target)
                                throw e
                            }
                            tasks.send(Task(start + offset, target))
                        }
                    }
                } finally {
                    tasks.close()
                }
            }
            observer.finishing()
        } catch (error: Exception) {
            val incomplete = created.filterNot(retained.nodes::contains)
            if (incomplete.isNotEmpty()) observer.cleanupStarted(incomplete.size)
            for (node in incomplete.asReversed()) {
                try {
                    rollbackCreated(node)
                } catch (failure: Exception) {
                    if (failure !== error) error.addSuppressed(failure)
                } finally {
                    observer.cleanupStep()
                }
            }
            if (error !is CancellationException && error.suppressed.isNotEmpty()) {
                throw IOException(appText(Msg.pc_could_not_fully_remove_the_incomplete, workerError(error.message.orEmpty())), error)
            }
            throw error
        } finally { publication?.finish() }
        !conflictEncountered
    }

    private fun completeSystemMove(
        moved: OperationNode,
        onCompleted: (OperationNode) -> Unit,
        observer: OperationObserver?
    ): Int {
        onCompleted(moved)
        if (!moved.isDirectory) observer?.fileProcessed()
        return 0
    }

    // Coroutine-owned, never shared between the producer and its parallel workers.
    internal class WorkerBuffer {
        val bytes by lazy(LazyThreadSafetyMode.NONE) { ByteArray(64 * 1024) }
    }

    private class Transfer(
        val options: TransferOptions,
        val onConflict: (suspend (TransferConflict) -> ConflictChoice)?,
        val directoryIdentity: (OperationNode) -> Any,
        val onMergedEntry: () -> Unit,
        val canReplaceTarget: (OperationNode) -> Boolean,
        val observer: OperationObserver?,
        val onBytes: (Int) -> Unit
    ) {
        val buffer = WorkerBuffer()
        val callbackLock = Any()
        var compatibilityCopy = false
        var syncUnsupported = false // Copy-based moves are sequential.
    }

    private data class MergeBranch(
        val sourceDirectories: Set<Any>,
        val destinationAncestors: Set<Any> = emptySet(),
        val sourceFolders: List<String> = emptyList(),
        val destinationFolders: List<String> = emptyList()
    )

    private suspend fun copyEntry(
        snapshot: Tree,
        destination: OperationNode,
        transfer: Transfer,
        onCompleted: (OperationNode) -> Unit,
        branch: MergeBranch? = null
    ): Int {
        currentCoroutineContext().ensureActive()
        val source = snapshot.node
        val onConflict = transfer.onConflict
        val options = transfer.options
        val move = options.move
        val name = options.targetName.takeIf { branch == null } ?: source.name
        val isDirectory = source.isDirectory
        val metadataStart = if (timings != null && !move && !isDirectory &&
            source is LocalOperationNode && destination is LocalOperationNode) System.nanoTime() else null
        var stats: ReplacementTimings? = null
        var writer: OutputStream? = null
        var directReplacement = false
        var replace: SafeReplacement? = null
        var newName = true
        val target = when {
            branch == null && options.sameParent -> {
                newName = false
                if (onConflict == null) throw FileAlreadyExistsException(name)
                val item = conflictItem(source, snapshot)
                when (onConflict(TransferConflict(item, item, canReplace = false, sameObject = true))) {
                    ConflictChoice.KEEP_BOTH -> createSiblingCopy(source, destination, move)
                    ConflictChoice.SKIP -> return 0
                    ConflictChoice.CANCEL -> throw CancellationException(appText(Msg.pc_operation_canceled))
                    ConflictChoice.REPLACE, ConflictChoice.MERGE -> throw IOException(appText(Msg.pc_cannot_replace_an_item_with_itself))
                }
            }
            else -> try {
                newTarget(destination, name, isDirectory, move, merging = branch != null && !move)
            } catch (error: FileAlreadyExistsException) {
                newName = false
                if (onConflict == null) throw error
                val existing = (error as? PublicationSession.Existing)?.node ?: destination.namedChild(name) ?: throw error
                val merge = if (isDirectory && existing.isDirectory) {
                    val parents = branch ?: MergeBranch(directoryIdentities(snapshot, transfer.directoryIdentity))
                    val identity = transfer.directoryIdentity(existing)
                    val insideSource = source.address.relation(existing.address) != Relation.DISTINCT
                    if (insideSource || identity in parents.sourceDirectories || identity in parents.destinationAncestors) {
                        null
                    } else {
                        parents.copy(
                            destinationAncestors = parents.destinationAncestors + identity,
                            sourceFolders = parents.sourceFolders + name,
                            destinationFolders = parents.destinationFolders + existing.name
                        )
                    }
                } else null
                if (branch != null && isDirectory && existing.isDirectory) {
                    return mergeDirectories(snapshot, existing, transfer,
                        merge ?: throw IOException(appText(Msg.pc_folders_overlap)), onCompleted)
                }
                val details = conflictItem(existing)
                val replacement = if (!isDirectory && (!source.address.rootSource || existing is ProtectedTarget) && transfer.canReplaceTarget(existing) &&
                    source.address.relation(existing.address) == Relation.DISTINCT
                ) existing.prepareReplacement(source) else null
                val canReplace = replacement != null
                val conflict = TransferConflict(
                    conflictItem(source, snapshot), details, canReplace, canMerge = merge != null,
                    sourceFolders = branch?.sourceFolders.orEmpty(),
                    destinationFolders = branch?.destinationFolders.orEmpty()
                )
                val metadataEnd = metadataStart?.let { System.nanoTime() }
                when (onConflict(conflict)) {
                    ConflictChoice.CANCEL -> throw CancellationException(appText(Msg.pc_operation_canceled))
                    ConflictChoice.SKIP -> return 0
                    ConflictChoice.MERGE -> {
                        if (!move) transfer.observer?.mergeStarted(snapshot.fileCount, snapshot.bytes)
                        return mergeDirectories(snapshot, existing, transfer,
                            merge ?: throw IOException(appText(Msg.pc_safe_merge_unavailable)), onCompleted)
                    }
                    ConflictChoice.KEEP_BOTH -> createSiblingCopy(source, destination, move)
                    ConflictChoice.REPLACE -> {
                        if (!canReplace) throw IOException(appText(Msg.pc_safe_replacement_unavailable))
                        replace = replacement
                        directReplacement = existing is LocalOperationNode
                        if (metadataStart != null) {
                            stats = timings
                            stats?.let { it.metadataNs += requireNotNull(metadataEnd) - metadataStart }
                        }
                        stats.timed(ReplacementStep.CREATE) {
                            val temporaryName = directMeasure(DirectMetric.NAME) {
                                ".pocket-commander-${UUID.randomUUID()}.tmp"
                            }
                            if (destination is LocalOperationNode && source is LocalOperationNode) {
                                val (node, output) = destination.createReplacement(temporaryName)
                                writer = output
                                node
                            } else destination.create(temporaryName, false)
                        }
                    }
                }
            }
        }
        val created = mutableListOf<OperationNode>()
        val parallel = options.parallelDirect && !move && newName && branch == null &&
            snapshot.fileCount > 1 && target is LocalOperationNode && target.address.isOrdinaryFileStorage() &&
            ((source is LocalOperationNode && source.address.isOrdinaryFileStorage()) ||
                (options.parallelZip && source.hasImmutableZipSnapshot()))
        val retained = if (parallel || options.keepCompletedOnCancel && !move && replace == null) RetainedFiles() else null
        val verifySingleSourceBeforeRemoval = move && !snapshot.directory && replace == null
        var timestampsSkipped: Int
        var completedNode: OperationNode = target
        try {
            // Never register a possible alias of the original for rollback.
            source.requireSeparate(target)
            created.add(target)
            val spaceStart = stats?.let { System.nanoTime() }
            if (destination is LocalOperationNode) {
                val bytes = snapshot.bytes
                val directory = destination.path.toFile()
                if (bytes != null && bytes > 0 && bytes > directory.usableSpace && directory.totalSpace > 0) {
                    throw IOException(appText(Msg.pc_not_enough_space))
                }
            }
            if (spaceStart != null) stats?.let { it.metadataNs += System.nanoTime() - spaceStart }
            if (move) checkDeletion(snapshot)
            val immutableZip = snapshot.node.hasImmutableZipSnapshot()
            // Standard copies to new Direct/SAF documents use the stream contract and length
            // checks. Keep read-back verification for moves, replacements, archives and privileged I/O.
            val standardCopy = !move && replace == null && source.address.isOrdinaryFileStorage() &&
                target.address.isOrdinaryFileStorage()
            val verifyContents = !standardCopy &&
                (move || !immutableZip || options.verifyZipDestination || replace != null)
            val verifyAsWritten = immutableZip && verifyContents && retained != null
            transfer.observer?.copyingStarted(snapshot.fileCount, snapshot.bytes)
            val result = if (parallel) {
                copyDirectTree(snapshot, target, created, transfer, requireNotNull(retained), standardCopy, verifyAsWritten)
            } else stats.timed(ReplacementStep.WRITE) {
                copyTree(snapshot, target, created, transfer, transfer.buffer,
                    retained.takeIf { !verifyContents || verifyAsWritten }, verifyAsWritten, standardCopy, writer, directReplacement)
            }
            // Verify source and destination structure before committing a copy.
            if (!verifyContents || verifyAsWritten) transfer.observer?.finishing()
            if (!verifySingleSourceBeforeRemoval && (move || !immutableZip)) {
                if (!standardCopy) transfer.observer?.sourceVerificationStarted(snapshot.fileCount, snapshot.bytes)
                stats.timed(ReplacementStep.SOURCE) {
                    verify(snapshot, transfer.buffer, sourceObserver = transfer.observer, verifyContents = !standardCopy)
                }
            }
            if (verifyContents && !verifyAsWritten)
                transfer.observer?.verificationStarted(snapshot.fileCount, snapshot.bytes)
            stats.timed(ReplacementStep.TARGET) {
                verify(result, transfer.buffer, transfer.observer, verifyContents = verifyContents && !verifyAsWritten,
                    displayName = if (replace != null) source.name else null,
                    retained = retained.takeIf { verifyContents && !verifyAsWritten })
            }
            transfer.observer?.finishing()
            // Standard and individually verified files have already been published by copyTree.
            if (!standardCopy && !verifyAsWritten && !parallel) publishTree(result)
            completedNode = result.node
            timestampsSkipped = restoreModifiedTimes(result, syncDirectories = move)
            currentCoroutineContext().ensureActive()
            if (source is AdbNode) source.capabilities()
            if (destination is ProtectedTarget) destination.checkLive()
            // Keep the potentially slow directory barrier before the final source check.
            if (move && replace == null) destination.syncMoveDirectory()
            // A single new file can be rolled back until its final source check succeeds.
            // Trees still need a preflight before any child is deleted, and replacements
            // must verify the source before committing over the old destination.
            if (verifySingleSourceBeforeRemoval) {
                source.requireSeparate(completedNode)
                transfer.observer?.sourceVerificationStarted(snapshot.fileCount, snapshot.bytes)
                verify(snapshot, transfer.buffer, sourceObserver = transfer.observer)
            }
            transfer.observer?.finishing()
            currentCoroutineContext().ensureActive()
            replace?.let { plan ->
                if (transfer.syncUnsupported) throw IOException(appText(Msg.pc_move_sync_failed))
                completedNode = stats.timed(ReplacementStep.PUBLISH) { plan.commit(target) }
                stats?.let { it.published++ }
            }
        } catch (error: Exception) {
            // A preflight or source-open failure can happen before the writer enters use().
            try { writer?.close() } catch (close: Exception) { error.addSuppressed(close) }
            val keep = if ((parallel || error is CancellationException) && retained != null) {
                transfer.observer?.filesKeptOnCancel(retained.fileCount)
                retained.nodes
            } else null
            val cleanupCount = if (keep == null) created.size else
                created.count { it !in keep || publication?.pending(it) == true }
            if (cleanupCount > 0) transfer.observer?.cleanupStarted(cleanupCount)
            var cleanupFailed = false
            for (node in created.asReversed()) {
                if (keep?.contains(node) == true && publication?.pending(node) != true) continue
                try {
                    rollbackCreated(node)
                } catch (failure: Exception) {
                    if (!cleanupFailed && failure !== error) error.addSuppressed(failure)
                    cleanupFailed = true
                } finally {
                    transfer.observer?.cleanupStep()
                }
            }
            if (error !is CancellationException && cleanupFailed) {
                throw IOException(appText(Msg.pc_could_not_fully_remove_the_incomplete, workerError(error.message.orEmpty())), error)
            }
            throw error
        } finally {
            writer?.close()
        }
        if (move) {
            // Past the rollback boundary. Never remove the verified copy or source on these failures.
            if (replace != null) {
                try {
                    destination.syncMoveDirectory()
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    throw IOException(appText(Msg.pc_move_replaced_sync_failed), error)
                }
            }
            if (publication?.preserveSources == true) {
                transfer.compatibilityCopy = true
                return timestampsSkipped
            }
            if (transfer.syncUnsupported) throw IOException(appText(Msg.pc_move_sync_unsupported))
            try {
                if (!verifySingleSourceBeforeRemoval) {
                    source.requireSeparate(completedNode)
                    if (destination is ProtectedTarget) destination.checkLive()
                }
                currentCoroutineContext().ensureActive()
                transfer.observer?.sourceRemovalStarted(snapshot.fileCount, snapshot.bytes, !verifySingleSourceBeforeRemoval)
                if (verifySingleSourceBeforeRemoval) {
                    snapshot.node.deleteEmpty()
                    transfer.observer?.sourceRemoved()
                } else remove(snapshot, transfer.observer, moving = true, worker = transfer.buffer)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                throw IOException(appText(Msg.pc_copy_saved_source_removal_incomplete, workerError(error.message.orEmpty())), error)
            }
        }
        if (branch != null) transfer.onMergedEntry()
        onCompleted(completedNode)
        return timestampsSkipped
    }

    private fun directoryIdentities(tree: Tree, identity: (OperationNode) -> Any): Set<Any> = buildSet {
        fun collect(entry: Tree) {
            if (entry.directory) {
                add(identity(entry.node))
                entry.children.forEach(::collect)
            }
        }
        collect(tree)
    }

    private suspend fun mergeDirectories(
        source: Tree, destination: OperationNode, transfer: Transfer,
        branch: MergeBranch, onCompleted: (OperationNode) -> Unit
    ): Int {
        var timestampsSkipped = 0
        var allCompleted = true
        if (transfer.options.move) source.node.checkDeletion()
        for (child in source.children) {
            var completed = false
            timestampsSkipped += copyEntry(child, destination, transfer, { completed = true }, branch = branch)
            allCompleted = allCompleted && completed
        }
        if (allCompleted) {
            currentCoroutineContext().ensureActive()
            if (transfer.options.move) {
                if (publication?.preserveSources == true) {
                    transfer.compatibilityCopy = true
                    return timestampsSkipped
                }
                if (source.node.children().isNotEmpty()) throw IOException(appText(Msg.pc_source_folder_changed_and_is_not))
                source.node.deleteEmpty()
            }
            onCompleted(destination)
        }
        return timestampsSkipped
    }

    suspend fun delete(source: OperationNode, observer: OperationObserver? = null, reportTreeTotals: Boolean = false) = withContext(Dispatchers.IO) {
        if (source is AdbNode) source.requireRemovalPermit()
        val tree = captureDeletion(source, 0, hashSetOf())
        if (reportTreeTotals) observer?.discoveredTotals(tree.fileCount, null)
        observer?.deletionPrepared(tree.fileCount)
        remove(tree, observer)
    }

    private suspend fun captureDeletion(node: OperationNode, depth: Int, parents: MutableSet<Any>,
        preparedDirectory: Boolean? = null): Tree {
        checkTree(node, depth, parents)
        val directory = preparedDirectory ?: node.prepareDeletion()
        if (!directory) return Tree(node, emptyList())
        val identity = node.identity
        parents.add(identity)
        try {
            var files = 0L
            val children = mutableListOf<Tree>()
            suspend fun add(item: OperationNode, prepared: Boolean? = null) {
                val child = captureDeletion(item, depth + 1, parents, prepared)
                children.add(child)
                files += child.fileCount
            }
            if (node is LocalOperationNode) node.visitLocalChildren(write = true) { item, attrs -> add(item, attrs.isDirectory) }
            else node.visitDeletionChildren { add(it) }
            return Tree(node, children, directory = true, fileCount = files)
        } finally {
            parents.remove(identity)
        }
    }

    private data class Tree(
        var node: OperationNode,
        val children: List<Tree>,
        var digest: ByteArray? = null,
        var originalModified: Long? = null,
        val directory: Boolean = false,
        val fileCount: Long = 1,
        val bytes: Long? = null
    )

    private suspend fun captureForOperation(node: OperationNode, observer: OperationObserver?, fs: DestinationFs): Tree {
        val tree = capture(node, 0, emptySet(), fs)
        observer?.discoveredTotals(tree.fileCount, tree.bytes)
        return tree
    }

    private suspend fun capture(
        node: OperationNode, depth: Int, parents: Set<Any>, fs: DestinationFs, listed: PropertyInfo? = null
    ): Tree {
        checkTree(node, depth, parents)
        val info = listed ?: when (node) {
            is LocalOperationNode, is OperationStorage.SafNode -> node.propertyInfo()
            else -> if (node.isDirectory) PropertyInfo(true) else PropertyInfo(false, node.size)
        }
        if (!info.directory) {
            fs.checkSize(info.size)
            return Tree(node, emptyList(), bytes = info.size)
        }

        val ancestors = parents + node.identity
        val children = mutableListOf<Tree>()
        var files = 0L
        var bytes: Long? = 0L
        suspend fun add(child: OperationNode, metadata: PropertyInfo? = null) {
            if (fs != DestinationFs.UNKNOWN) fs.checkName(child.name)
            val entry = capture(child, depth + 1, ancestors, fs, metadata)
            children.add(entry)
            files += entry.fileCount
            bytes = bytes?.let { sum ->
                entry.bytes?.takeIf { it <= Long.MAX_VALUE - sum }?.let { sum + it }
            }
        }
        if (node is LocalOperationNode) {
            node.visitLocalChildren(write = false) { item, attrs ->
                add(item, PropertyInfo(attrs.isDirectory, attrs.size().takeIf { attrs.isRegularFile }))
            }
        } else node.children().forEach { add(it) }
        return Tree(node, children, directory = true, fileCount = files, bytes = bytes)
    }

    private class RetainedFiles {
        val nodes = hashSetOf<OperationNode>()
        val parents = ArrayDeque<OperationNode>()
        var fileCount = 0
            private set
        @Synchronized fun keep(file: OperationNode, ancestors: List<OperationNode>) {
            if (nodes.add(file)) fileCount++
            nodes.addAll(ancestors)
        }
        fun keep(file: OperationNode) {
            if (nodes.add(file)) fileCount++
            for (index in parents.lastIndex downTo 0) {
                if (!nodes.add(parents[index])) break
            }
        }
    }

    // The producer owns namespace mutations; two workers consume a bounded queue of leaves.
    private suspend fun copyDirectTree(
        tree: Tree, target: OperationNode, created: MutableList<OperationNode>,
        transfer: Transfer, retained: RetainedFiles, standardCopy: Boolean, verifyAsWritten: Boolean
    ): Tree = coroutineScope {
        data class Leaf(val source: Tree, val result: Tree, val parents: List<OperationNode>)
        val leaves = Channel<Leaf>(2)
        repeat(2) {
            launch {
                val worker = WorkerBuffer()
                try {
                    for (leaf in leaves) {
                        val result = copyTree(leaf.source, leaf.result.node, created, transfer, worker,
                            verifyAsWritten = verifyAsWritten, standardCopy = standardCopy)
                        if (publication?.pending(leaf.result.node) == true) publishTree(result)
                        retained.keep(leaf.result.node, leaf.parents)
                        leaf.result.node = result.node
                        leaf.result.originalModified = result.originalModified
                    }
                } catch (error: CancellationException) {
                    this@coroutineScope.cancel(error)
                    throw error
                }
            }
        }
        suspend fun prepare(entry: Tree, output: OperationNode, parents: List<OperationNode>): Tree {
            currentCoroutineContext().ensureActive()
            if (!entry.directory) {
                val result = Tree(output, emptyList())
                leaves.send(Leaf(entry, result, parents))
                return result
            }
            val info = entry.node.propertyInfo()
            if (!info.directory) throw IOException(appText(Msg.pc_folder_contents_changed))
            val ancestors = parents + output
            val children = mapChildren(entry, output, created, false) { child, createdChild ->
                prepare(child, createdChild, ancestors)
            }
            return Tree(output, children, originalModified = info.modified ?: optionalTimestamp { entry.node.lastModified }, directory = true)
        }
        try {
            prepare(tree, target, emptyList())
        } finally {
            leaves.close()
        }
    }

    private suspend fun mapChildren(
        source: Tree, parent: OperationNode, created: MutableList<OperationNode>, move: Boolean,
        process: suspend (Tree, OperationNode) -> Tree
    ): List<Tree> {
        val result = ArrayList<Tree>(source.children.size)
        var index = 0
        while (index < source.children.size) {
            currentCoroutineContext().ensureActive()
            val first = source.children[index]
            val batch = if (first.directory || publication == null) {
                listOf(parent.create(first.node.name, first.directory))
            } else {
                var end = index + 1
                while (end < source.children.size && end - index < PUBLICATION_BATCH && !source.children[end].directory) end++
                // Parent just created by this command. Publication still atomically rejects late conflicts.
                requireNotNull(publication).create(parent, source.children.subList(index, end).map { it.node.name },
                    move, prechecked = true)
            }
            created.addAll(batch)
            for (child in batch) {
                val entry = source.children[index++]
                try { entry.node.requireSeparate(child) } catch (e: Exception) {
                    created.remove(child)
                    throw e
                }
                result.add(process(entry, child))
            }
        }
        return result
    }

    private suspend fun copyTree(
        tree: Tree,
        target: OperationNode,
        created: MutableList<OperationNode>,
        transfer: Transfer,
        worker: WorkerBuffer,
        retained: RetainedFiles? = null,
        verifyAsWritten: Boolean = false,
        standardCopy: Boolean = false,
        writer: OutputStream? = null,
        directReplacement: Boolean = false
    ): Tree {
        currentCoroutineContext().ensureActive()
        val source = tree.node
        val attributes = if (standardCopy) source.propertyInfo() else (source as? LocalOperationNode)?.propertyInfo()
        val modified = if (attributes != null) attributes.modified else optionalTimestamp { source.lastModified }
        if (standardCopy && attributes?.directory != tree.directory)
            throw IOException(appText(Msg.pc_folder_contents_changed))
        if (attributes?.directory ?: source.isDirectory) {
            retained?.parents?.addLast(target)
            try {
                return Tree(target, mapChildren(tree, target, created, transfer.options.move) { item, child ->
                    copyTree(item, child, created, transfer, worker, retained, verifyAsWritten, standardCopy)
                }, originalModified = modified, directory = true)
            } finally {
                retained?.parents?.removeLast()
            }
        }
        synchronized(transfer.callbackLock) { transfer.observer?.fileStarted(source.name) }
        // A su pipe serves one request at a time. Drain it before sending write frames.
        val hash = if (standardCopy) null else MessageDigest.getInstance("SHA-256")
        val stream = if (source is AdbNode && source.mode == ReadMode.SU &&
            target is ProtectedTarget && target.mode == ReadMode.SU) {
            val job = currentCoroutineContext()
            target.openSnapshot(source) { job.ensureActive() }
        } else source.openRead()
        val copied = stream.use { input ->
            synchronized(transfer.callbackLock) { transfer.observer?.sourceReadStarted() }
            val sink = if (writer == null) target.openWrite()
                else (target as LocalOperationNode).checkReplacementWriter(writer)
            sink.use { output ->
                val bytes = measureReplacementContent(writer) {
                    transferBytes(input, output, hash, target.destinationFs, worker.bytes) { count ->
                        synchronized(transfer.callbackLock) {
                            transfer.onBytes(count)
                            transfer.observer?.bytesProcessed(count.toLong())
                        }
                    }
                }
                // A repeated early EOF can yield matching digests for an incomplete prefix.
                if (tree.bytes?.let { it != bytes } == true || attributes?.size?.let { it != bytes } == true)
                    throw IOException(appText(Msg.pc_copy_size_mismatch))
                if (transfer.options.move || directReplacement) {
                    val context = currentCoroutineContext()
                    context.ensureActive()
                    output.flush()
                    context.ensureActive()
                    if (transfer.options.move) {
                        if (!target.syncMoveFile(output)) transfer.syncUnsupported = true
                    }
                    context.ensureActive()
                }
                bytes
            }
        }
        if (standardCopy) {
            val after = source.propertyInfo()
            val destinationInfo = target.propertyInfo()
            if (after.directory || destinationInfo.directory ||
                after.size?.let { it != copied } == true || destinationInfo.size?.let { it != copied } == true
            ) throw IOException(appText(Msg.pc_copy_size_mismatch))
            if (modified != null && after.modified != modified)
                throw IOException(appText(Msg.pc_size_or_modification_time_changed_refresh))
        }
        if (target is ProtectedTarget && source.size != null && source.size != target.size)
            throw IOException(appText(Msg.pc_copy_size_mismatch))
        val sum = hash?.digest()
        tree.digest = sum
        synchronized(transfer.callbackLock) { transfer.observer?.fileWritten() }
        val result = Tree(target, emptyList(), sum, modified)
        if (verifyAsWritten) {
            transfer.observer?.verificationStarted()
            verify(result, worker, transfer.observer)
        }
        if (standardCopy || verifyAsWritten) publishTree(result)
        retained?.keep(target)
        if (standardCopy) synchronized(transfer.callbackLock) { transfer.observer?.fileProcessed() }
        return result
    }

    private suspend fun restoreModifiedTimes(tree: Tree, syncDirectories: Boolean = false): Int {
        currentCoroutineContext().ensureActive()
        var skipped = 0
        for (child in tree.children) skipped += restoreModifiedTimes(child, syncDirectories)
        val timestamp = tree.originalModified
        if (timestamp != null && optionalTimestamp { tree.node.setLastModified(timestamp) } != true) skipped++
        if (syncDirectories && tree.directory) tree.node.syncMoveDirectory()
        return skipped
    }

    private fun <T> optionalTimestamp(read: () -> T?): T? = try {
        read()
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        null
    }

    private suspend fun createSiblingCopy(source: OperationNode, directory: OperationNode, move: Boolean): OperationNode {
        val name = source.name
        val isDirectory = source.isDirectory
        val dot = name.lastIndexOf('.')
        val extensionStart = if (!isDirectory && dot > 0 && dot < name.lastIndex) dot else name.length
        val originalStem = name.substring(0, extensionStart)
        val stem = originalStem.replace(copySuffix, "").ifEmpty { originalStem }
        val extension = name.substring(extensionStart)
        for (number in 1..10_000) {
            currentCoroutineContext().ensureActive()
            try {
                return newTarget(directory, "$stem ($number)$extension", isDirectory, move)
            } catch (_: FileAlreadyExistsException) {
                // Creation itself detects a competing file, including after a directory was listed.
            }
        }
        throw IOException(appText(Msg.pc_could_not_find_an_available_name))
    }

    private suspend fun conflictItem(node: OperationNode, snapshot: Tree? = null): ConflictItem {
        val local = (node as? LocalOperationNode)?.propertyInfo()
        if (local != null && !local.directory) return ConflictItem(node.name, false, local.size, local.modified)
        val directory = local?.directory ?: node.isDirectory
        val size = try {
            if (!directory) node.size
            else if (snapshot != null) snapshot.bytes
            else properties(listOf(node)).takeUnless { it.incomplete }?.size
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
        return ConflictItem(node.name, directory, size, optionalTimestamp { node.lastModified })
    }

    private suspend fun verify(
        tree: Tree, worker: WorkerBuffer, observer: OperationObserver? = null, sourceObserver: OperationObserver? = null,
        verifyContents: Boolean = true, retained: RetainedFiles? = null, displayName: String? = null
    ) {
        currentCoroutineContext().ensureActive()
        if (tree.node.isDirectory) {
            if (tree.node.children().map { it.identity }.toSet() != tree.children.map { it.node.identity }.toSet()) {
                throw IOException(appText(Msg.pc_folder_contents_changed))
            }
            retained?.parents?.addLast(tree.node)
            try {
                tree.children.forEach { verify(it, worker, observer, sourceObserver, verifyContents, retained) }
            } finally {
                retained?.parents?.removeLast()
            }
        } else if (verifyContents && tree.digest != null) {
            if (observer != null) observer.fileStarted(displayName ?: publication?.displayName(tree.node) ?: tree.node.name)
            else sourceObserver?.fileStarted(tree.node.name)
            if (!tree.digest.contentEquals(tree.node.openRead().use { input ->
                    sourceObserver?.sourceReadStarted()
                    if (observer == null) digest(input, worker.bytes) { sourceObserver?.sourceBytesVerified(it.toLong()) }
                    else digest(input, worker.bytes) { observer.bytesVerified(it.toLong()) }
                })) {
                throw IOException(appText(Msg.pc_file_content_verification_failed))
            }
            retained?.keep(tree.node)
            observer?.fileProcessed()
            sourceObserver?.sourceFileVerified()
        }
    }

    private suspend fun remove(tree: Tree, observer: OperationObserver? = null, moving: Boolean = false, worker: WorkerBuffer = WorkerBuffer()) {
        currentCoroutineContext().ensureActive()
        tree.children.forEach { remove(it, observer, moving, worker) }
        currentCoroutineContext().ensureActive()
        if (tree.digest != null) verify(tree, worker, sourceObserver = observer.takeIf { moving })
        currentCoroutineContext().ensureActive()
        if (observer != null && !tree.directory) observer.fileStarted(tree.node.name)
        tree.node.deleteEmpty()
        if (!tree.directory) {
            if (moving) observer?.sourceRemoved() else observer?.fileProcessed()
        }
    }

    private suspend fun checkDeletion(tree: Tree) {
        currentCoroutineContext().ensureActive()
        tree.node.checkDeletion()
        tree.children.forEach { checkDeletion(it) }
    }

    private suspend fun checkTree(node: OperationNode, depth: Int, parents: Set<Any>) {
        currentCoroutineContext().ensureActive()
        if (depth > 128 || node.identity in parents) throw IOException(appText(Msg.pc_cycle_detected_or_folder_nesting_too))
    }

    private suspend fun digest(
        input: InputStream,
        buffer: ByteArray,
        onBytes: (Int) -> Unit = {}
    ): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        transferBytes(input, null, digest, DestinationFs.UNKNOWN, buffer, onBytes)
        return digest.digest()
    }

    private suspend fun transferBytes(
        input: InputStream,
        output: OutputStream?,
        digest: MessageDigest?,
        fs: DestinationFs,
        buffer: ByteArray,
        onBytes: (Int) -> Unit
    ): Long {
        val context = currentCoroutineContext()
        var bytes = 0L
        while (true) {
            context.ensureActive()
            val read = input.read(buffer)
            context.ensureActive()
            if (read < 0) return bytes
            bytes = Math.addExact(bytes, read.toLong())
            if (fs == DestinationFs.FAT32) fs.checkSize(bytes)
            output?.write(buffer, 0, read)
            digest?.update(buffer, 0, read)
            onBytes(read)
        }
    }
}

private fun ObjectAddress.isOrdinaryFileStorage(): Boolean =
    (local != null || document != null) && !rootSource && !protectedAdb && !isolatedArchiveSource
