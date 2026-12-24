package com.famicombro.pocketcommander.filesystem

import android.system.Os
import com.famicombro.pocketcommander.R.string as Msg
import com.famicombro.pocketcommander.appText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** One instance per command, shared by the sequential producer and its copy workers. */
internal class PublicationSession(
    private val log: PublicationLog,
    private val ask: suspend (Boolean) -> Boolean = {
        PublicationPrompts.ask(PublicationPrompts.Kind.MOVE)
    },
    private val publish: (OperationNode, OperationNode, String) -> OperationNode = ::commitNewName
) {
    private data class Stage(val parent: OperationNode, val row: PendingFile, val finalName: String,
                             @Volatile var result: OperationNode? = null)
    private val stages = ConcurrentHashMap<OperationNode, Stage>()
    private val capabilities = mutableMapOf<String, Boolean>()
    private val noMarkers = mutableSetOf<Long>()
    private var lastParent: OperationNode? = null
    private var lastSupported = false
    // The consent belongs to the command, including replacements that bypass staging.
    var preserveSources = false
        private set

    private fun ticket(parent: OperationNode, name: String, temporary: Boolean): PendingFile {
        val id = UUID.randomUUID().toString()
        return PendingFile(parent.identity.toString(), if (temporary) ".pc-$id.tmp" else name, temporary, id)
    }

    private fun identify(row: PendingFile, file: OperationNode) {
        if (file !is LocalOperationNode || log !is PublicationJournal) {
            row.identity = file.identity.toString()
        } else {
            val stat = Os.lstat(file.path.toString())
            row.identity = "${stat.st_dev}:${stat.st_ino}"
            if (row.temporary && stat.st_dev !in noMarkers) {
                val secret = UUID.randomUUID().toString()
                try {
                    val fd = Os.open(file.path.toString(), android.system.OsConstants.O_RDONLY or
                        android.system.OsConstants.O_NOFOLLOW or android.system.OsConstants.O_NONBLOCK, 0)
                    try {
                        val opened = Os.fstat(fd)
                        if (opened.st_dev != stat.st_dev || opened.st_ino != stat.st_ino ||
                            !android.system.OsConstants.S_ISREG(opened.st_mode) || opened.st_nlink != 1L)
                            throw IOException(appText(Msg.pc_item_was_replaced))
                        val descriptor = android.os.ParcelFileDescriptor.dup(fd)
                        descriptor.use {
                            Os.setxattr("/proc/self/fd/${it.fd}", PublicationJournal.MARK, secret.toByteArray(), 1)
                        }
                        row.marker = secret
                    } finally { Os.close(fd) }
                } catch (e: android.system.ErrnoException) {
                    // Without a durable ownership marker recovery must leave the object alone.
                    if (e.errno == android.system.OsConstants.EOPNOTSUPP || e.errno == android.system.OsConstants.ENOSYS)
                        noMarkers.add(stat.st_dev)
                }
            }
        }
    }

    private suspend fun supported(parent: OperationNode, move: Boolean): Boolean {
        val safe = if (parent === lastParent) lastSupported else capability(parent).also {
            lastParent = parent
            lastSupported = it
        }
        if (!safe && move && !preserveSources) {
            if (!ask(true)) throw CancellationException(appText(Msg.pc_operation_canceled))
            preserveSources = true
        }
        return safe
    }

    private fun capability(parent: OperationNode): Boolean {
        val key = when (parent) {
            is LocalOperationNode -> if (log is PublicationJournal) "local:" + Os.lstat(parent.path.toString()).st_dev else "local"
            is ProtectedTarget -> "protected:" + parent.mode
            else -> "provider"
        }
        // SAF exposes rename capability, but no atomic no-replace contract.
        return capabilities.getOrPut(key) { key != "provider" && probe(parent) }
    }

    private fun probe(parent: OperationNode): Boolean {
        val first = ticket(parent, "", true)
        val second = ticket(parent, "", true)
        val pair = listOf(first, second)
        log.intend(pair)
        var file = parent.create(first.name, false)
        try {
            identify(first, file)
            second.identity = first.identity
            second.marker = first.marker
            log.identify(pair)
            file = publish(parent, file, second.name)
            return true
        } catch (_: PublicationUnavailable) {
            return false
        } finally {
            removeOwned(file)
            log.forget(pair)
        }
    }

    class Existing(val node: OperationNode) : FileAlreadyExistsException(node.name)

    suspend fun create(parent: OperationNode, names: List<String>, move: Boolean, prechecked: Boolean = false,
                       merging: Boolean = false): List<OperationNode> {
        require(names.size in 1..PUBLICATION_BATCH)
        val safe = supported(parent, move)
        for (name in names) {
            validateOperationName(name)
            parent.destinationFs.checkName(name)
            // Avoid a durable intent for known merge conflicts. CREATE_NEW still guards late arrivals.
            if ((safe || merging) && !prechecked && parent is LocalOperationNode)
                parent.namedChild(name)?.let { throw Existing(it) }
        }
        val rows = names.map { ticket(parent, it, safe) }
        log.intend(rows)
        val nodes = ArrayList<OperationNode>(names.size)
        try {
            rows.forEachIndexed { index, row ->
                currentCoroutineContext().ensureActive()
                val child = if (safe && parent is ProtectedTarget) parent.createStage(row.name, names[index])
                    else parent.create(row.name, false)
                nodes.add(child)
                identify(row, child)
            }
            log.identify(rows)
            nodes.forEachIndexed { i, file -> stages[file] = Stage(parent, rows[i], names[i]) }
            return nodes
        } catch (failure: Exception) {
            for (index in nodes.indices.reversed()) {
                try {
                    checkOwned(rows[index], nodes[index])
                    removeOwned(nodes[index])
                } catch (e: Exception) { failure.addSuppressed(e) }
            }
            if (failure.suppressed.isEmpty()) log.forget(rows)
            throw failure
        }
    }

    fun displayName(node: OperationNode) = stages[node]?.finalName ?: node.name
    fun pending(node: OperationNode) = stages[node]?.let { it.result == null } == true

    fun commit(node: OperationNode): OperationNode {
        val stage = stages[node] ?: return node
        stage.result?.let { return it }
        checkOwned(stage.row, node)
        val result = if (stage.row.temporary) publish(stage.parent, node, stage.finalName) else node
        stage.result = result
        if (stage.row.marker.isNotEmpty() && result is LocalOperationNode) {
            runCatching {
                val path = result.path.toString()
                checkOwned(stage.row, result)
                if (Os.getxattr(path, PublicationJournal.MARK).contentEquals(stage.row.marker.toByteArray()))
                    Os.removexattr(path, PublicationJournal.MARK)
            }
        }
        return result
    }

    private fun checkOwned(row: PendingFile, node: OperationNode) {
        if (node !is LocalOperationNode || log !is PublicationJournal) return
        val path = node.path.toString()
        val stat = Os.lstat(path)
        if (row.identity != "${stat.st_dev}:${stat.st_ino}" || !android.system.OsConstants.S_ISREG(stat.st_mode) ||
            stat.st_nlink != 1L) throw IOException(appText(Msg.pc_item_was_replaced))
        if (row.marker.isNotEmpty() && node.name == row.name &&
            !Os.getxattr(path, PublicationJournal.MARK).contentEquals(row.marker.toByteArray()))
            throw IOException(appText(Msg.pc_item_was_replaced))
    }

    fun rollback(node: OperationNode) {
        val stage = stages[node]
        val owned = stage?.result ?: node
        if (stage != null) checkOwned(stage.row, owned)
        removeOwned(owned)
        if (stage != null) stage.result = node
    }

    fun finish() {
        val completed = stages.values.mapNotNull { if (it.result != null) it.row else null }
        stages.clear()
        // A stale journal record is safer than reporting failure after a committed move.
        if (completed.isNotEmpty()) runCatching { log.forget(completed) }
    }
}

private fun removeOwned(node: OperationNode) {
    if (node is ProtectedTarget) node.cleanup() else node.deleteEmpty()
}

private fun commitNewName(parent: OperationNode, node: OperationNode, name: String): OperationNode =
    when (node) {
        is LocalOperationNode -> node.publishAs(parent as LocalOperationNode, name)
        is ProtectedTarget -> node.publishAs(name)
        else -> throw IOException(appText(Msg.pc_publish_unavailable))
    }
