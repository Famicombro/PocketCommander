package com.famicombro.pocketcommander.filesystem

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.FileAlreadyExistsException
import java.security.MessageDigest

internal interface OperationNode {
    val name: String
    val isDirectory: Boolean
    val identity: Any
    val creationTime: Long?
    val lastModified: Long?
    val size: Long?
    fun children(): List<OperationNode>
    suspend fun propertyChildren(onSkipped: () -> Unit): List<OperationNode> = children()
    fun openRead(): InputStream
    fun openWrite(): OutputStream
    fun create(name: String, directory: Boolean): OperationNode
    fun checkDeletion()
    fun deleteEmpty()
    fun setLastModified(value: Long): Boolean = false
}

internal data class FileProperties(
    val size: Long,
    val files: Long,
    val folders: Long,
    val incomplete: Boolean,
    val modified: Long?,
    val created: Long?
)
internal data class OperationFailure(val item: String, val reason: String)
internal data class FileProgress(val item: String = "", val completed: Int = 0, val bytes: Long = 0)

internal class FileOperations {
    suspend fun properties(items: List<OperationNode>): FileProperties = withContext(Dispatchers.IO) {
        var bytes = 0L
        var files = 0L
        var folders = 0L
        var incomplete = false
        suspend fun count(node: OperationNode, depth: Int, parents: Set<Any>) {
            try {
                checkTree(node, depth, parents)
                if (node.isDirectory) {
                    if (depth > 0) folders++
                    val ancestors = parents + node.identity
                    node.propertyChildren { incomplete = true }.forEach { count(it, depth + 1, ancestors) }
                } else {
                    files++
                    val size = node.size
                    if (size == null) incomplete = true else bytes = Math.addExact(bytes, size)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                incomplete = true
            }
        }
        items.forEach { count(it, 0, emptySet()) }
        currentCoroutineContext().ensureActive()
        val single = items.singleOrNull()
        FileProperties(bytes, files, folders, incomplete,
            optionalTimestamp { single?.lastModified }, optionalTimestamp { single?.creationTime })
    }

    suspend fun copy(
        source: OperationNode,
        destination: OperationNode,
        move: Boolean,
        sameParent: Boolean = false,
        onBytes: (Int) -> Unit = {}
    ) = withContext(Dispatchers.IO) {
        if (move && sameParent) throw IOException("Объект уже находится в каталоге назначения")
        val created = mutableListOf<OperationNode>()
        val snapshot = capture(source, 0, emptySet())
        if (destination is LocalOperationNode) {
            val bytes = treeSize(snapshot)
            val directory = destination.path.toFile()
            if (bytes != null && directory.totalSpace > 0 && bytes > directory.usableSpace) {
                throw IOException("Недостаточно места")
            }
        }
        if (move) checkDeletion(snapshot)
        val copied = try {
            val result = copyTree(snapshot, destination, created, onBytes, chooseCopyName = sameParent)
            // Verify source, destination and the full directory structure before committing a copy.
            verify(snapshot)
            verify(result)
            currentCoroutineContext().ensureActive()
            result
        } catch (error: Exception) {
            val cleanup = created.asReversed().mapNotNull { node ->
                try {
                    node.deleteEmpty()
                    null
                } catch (failure: Exception) {
                    failure
                }
            }
            cleanup.forEach(error::addSuppressed)
            if (error !is CancellationException && cleanup.isNotEmpty()) {
                throw IOException("${error.message.orEmpty()} Не удалось полностью убрать незавершённую копию.", error)
            }
            throw error
        }
        val timestampsSkipped = restoreModifiedTimes(copied)
        currentCoroutineContext().ensureActive()
        if (move) {
            try {
                withContext(NonCancellable) { remove(snapshot) }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                throw IOException("Копия сохранена. Исходный объект удалён не полностью: ${error.message.orEmpty()}", error)
            }
        }
        timestampsSkipped
    }

    suspend fun delete(source: OperationNode) = withContext(Dispatchers.IO) {
        val tree = capture(source, 0, emptySet())
        checkDeletion(tree)
        remove(tree)
    }

    private data class Tree(
        val node: OperationNode,
        val children: List<Tree>,
        var digest: ByteArray? = null,
        val originalModified: Long? = null
    )

    private suspend fun capture(node: OperationNode, depth: Int, parents: Set<Any>): Tree {
        checkTree(node, depth, parents)
        return Tree(node, if (node.isDirectory) {
            node.children().map { capture(it, depth + 1, parents + node.identity) }
        } else emptyList())
    }

    private suspend fun treeSize(tree: Tree): Long? {
        currentCoroutineContext().ensureActive()
        if (!tree.node.isDirectory) return tree.node.size
        var total = 0L
        for (child in tree.children) total = Math.addExact(total, treeSize(child) ?: return null)
        return total
    }

    private suspend fun copyTree(
        tree: Tree,
        directory: OperationNode,
        created: MutableList<OperationNode>,
        onBytes: (Int) -> Unit,
        chooseCopyName: Boolean = false
    ): Tree {
        currentCoroutineContext().ensureActive()
        val source = tree.node
        val modified = optionalTimestamp { source.lastModified }
        val target = if (chooseCopyName) createSiblingCopy(source, directory) else directory.create(source.name, source.isDirectory)
        created.add(target)
        if (source.isDirectory) {
            return Tree(target, tree.children.map { copyTree(it, target, created, onBytes) }, originalModified = modified)
        }
        val sum = source.openRead().use { input ->
            target.openWrite().use { output -> digest(input, output, onBytes) }
        }
        tree.digest = sum
        return Tree(target, emptyList(), sum, modified)
    }

    private suspend fun restoreModifiedTimes(tree: Tree): Int {
        currentCoroutineContext().ensureActive()
        var skipped = 0
        for (child in tree.children) skipped += restoreModifiedTimes(child)
        val timestamp = tree.originalModified
        if (timestamp != null && optionalTimestamp { tree.node.setLastModified(timestamp) } != true) skipped++
        return skipped
    }

    private fun <T> optionalTimestamp(read: () -> T?): T? = try {
        read()
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        null
    }

    private suspend fun createSiblingCopy(source: OperationNode, directory: OperationNode): OperationNode {
        val name = source.name
        val isDirectory = source.isDirectory
        val dot = name.lastIndexOf('.')
        val extensionStart = if (!isDirectory && dot > 0 && dot < name.lastIndex) dot else name.length
        val stem = name.substring(0, extensionStart)
        val extension = name.substring(extensionStart)
        for (number in 1..10_000) {
            currentCoroutineContext().ensureActive()
            try {
                return directory.create("$stem ($number)$extension", isDirectory)
            } catch (_: FileAlreadyExistsException) {
                // Creation itself detects a competing file, including after a directory was listed.
            }
        }
        throw IOException("Не удалось подобрать свободное имя для копии")
    }

    private suspend fun verify(tree: Tree) {
        currentCoroutineContext().ensureActive()
        if (tree.node.isDirectory) {
            if (tree.node.children().map { it.identity }.toSet() != tree.children.map { it.node.identity }.toSet()) {
                throw IOException("Содержимое каталога изменилось")
            }
            tree.children.forEach { verify(it) }
        } else if (tree.digest != null && !tree.digest.contentEquals(tree.node.openRead().use { digest(it) })) {
            throw IOException("Проверка содержимого файла не пройдена")
        }
    }

    private suspend fun remove(tree: Tree) {
        currentCoroutineContext().ensureActive()
        tree.children.forEach { remove(it) }
        currentCoroutineContext().ensureActive()
        if (tree.digest != null) verify(tree)
        tree.node.deleteEmpty()
    }

    private suspend fun checkDeletion(tree: Tree) {
        currentCoroutineContext().ensureActive()
        tree.node.checkDeletion()
        tree.children.forEach { checkDeletion(it) }
    }

    private suspend fun checkTree(node: OperationNode, depth: Int, parents: Set<Any>) {
        currentCoroutineContext().ensureActive()
        if (depth > 128 || node.identity in parents) throw IOException("Обнаружен цикл или слишком глубокий каталог")
    }

    private suspend fun digest(
        input: InputStream,
        output: OutputStream? = null,
        onBytes: (Int) -> Unit = {}
    ): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        while (true) {
            currentCoroutineContext().ensureActive()
            val read = input.read(buffer)
            if (read < 0) return digest.digest()
            output?.write(buffer, 0, read)
            digest.update(buffer, 0, read)
            onBytes(read)
        }
    }
}
