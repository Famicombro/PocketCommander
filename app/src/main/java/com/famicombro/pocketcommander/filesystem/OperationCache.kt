package com.famicombro.pocketcommander.filesystem

import com.famicombro.pocketcommander.R.string as Msg
import com.famicombro.pocketcommander.appText
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes

/** Private scratch space. All allocation and cleanup calls belong on an I/O thread. */
internal class OperationCache(
    private val cacheDir: File,
    private val byteLimit: Long = 512L * 1024 * 1024,
    private val maxAgeMillis: Long = 24L * 60 * 60 * 1000,
    private val now: () -> Long = System::currentTimeMillis,
    private val availableBytes: () -> Long? = { cacheDir.usableSpace.takeIf { cacheDir.totalSpace > 0 } }
) {
    private val root = cacheDir.toPath().resolve("file-operations")
    private val active = mutableMapOf<Path, Long>()

    inner class Stage internal constructor(val directory: File) : Closeable {
        override fun close() = release(directory.toPath())
    }

    private data class Entry(val path: Path, val bytes: Long, val modified: Long)

    @Synchronized
    fun create(expectedBytes: Long? = null, anonymous: Boolean = false): Stage {
        Files.createDirectories(root)
        if (!Files.isDirectory(root, NOFOLLOW_LINKS)) throw IOException(appText(Msg.pc_could_not_isolate_copy))
        val expected = expectedBytes?.coerceAtLeast(0) ?: 0
        trim(expected)
        if (expected > 0 && availableBytes()?.let { expected > it } == true)
            throw IOException(appText(Msg.pc_not_enough_space))
        val directory = Files.createTempDirectory(root, "op-")
        active[directory] = if (anonymous) expected else 0
        return Stage(directory.toFile())
    }

    @Synchronized
    fun trim(expectedBytes: Long = 0) {
        var firstFailure: IOException? = null
        var failures = 0
        fun recordFailure(error: IOException) {
            if (firstFailure == null) firstFailure = error
            failures++
        }
        val stages = if (Files.isDirectory(root, NOFOLLOW_LINKS))
            scan(root, ::recordFailure) { name, directory -> directory && ownedStage.matches(name) } else emptyList()
        val entries = stages + scan(cacheDir.toPath(), ::recordFailure) { name, directory ->
            if (directory) legacyDirectory.matches(name) else legacyFile.matches(name)
        }
        var used = active.values.fold(0L, ::sumBytes)
        for (entry in entries) used = sumBytes(used, entry.bytes)
        val idleLimit = (byteLimit - expectedBytes).coerceAtLeast(0)
        val cutoff = now() - maxAgeMillis
        for (entry in entries.asSequence().filter { it.path !in active }.sortedBy { it.modified }) {
            val shortOfSpace = expectedBytes > 0 && availableBytes()?.let { expectedBytes > it } == true
            if ((entry.modified <= cutoff || used > idleLimit || shortOfSpace) && delete(entry.path, ::recordFailure))
                used = (used - entry.bytes).coerceAtLeast(0)
        }
        firstFailure?.let { logOperationFailure(FailureEvent.CACHE_TRIM, it, failures) }
    }

    @Synchronized
    private fun release(path: Path) {
        if (active.remove(path) != null) delete(path) { logOperationFailure(FailureEvent.STAGE_RELEASE, it) }
    }

    private fun scan(directory: Path, onFailure: (IOException) -> Unit, owns: (String, Boolean) -> Boolean): List<Entry> = try {
        Files.newDirectoryStream(directory).use { paths ->
            paths.mapNotNull { path ->
                val info = attributes(path) ?: return@mapNotNull null
                if ((!info.isRegularFile && !info.isDirectory) || !owns(path.fileName.toString(), info.isDirectory))
                    return@mapNotNull null
                val bytes = if (info.isDirectory) try {
                    Files.newDirectoryStream(path).use { children ->
                        children.fold(0L) { total, child ->
                            sumBytes(total, attributes(child)?.takeIf { it.isRegularFile }?.size() ?: 0)
                        }
                    }
                } catch (error: IOException) {
                    onFailure(error)
                    return@mapNotNull null
                } else info.size()
                Entry(path, bytes, info.lastModifiedTime().toMillis())
            }
        }
    } catch (error: IOException) {
        onFailure(error)
        emptyList()
    }

    private fun attributes(path: Path): BasicFileAttributes? = try {
        Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
    } catch (_: IOException) {
        null
    }

    private fun delete(path: Path, onFailure: (IOException) -> Unit): Boolean = try {
        val info = attributes(path)
        if (info?.isDirectory == true) {
            // Each staging directory contains only flat scratch files. Never recurse or follow links.
            Files.newDirectoryStream(path).use { entries ->
                for (entry in entries) if (attributes(entry)?.isRegularFile == true) Files.deleteIfExists(entry)
            }
        } else if (info != null && !info.isRegularFile) throw IOException()
        Files.deleteIfExists(path)
        true
    } catch (error: IOException) {
        onFailure(error)
        false
    }

    private fun sumBytes(first: Long, second: Long): Long =
        if (Long.MAX_VALUE - first < second) Long.MAX_VALUE else first + second

    companion object {
        private val ownedStage = Regex("op-[0-9]+")
        private val legacyFile = Regex("(archive-[0-9]+\\.zip|view-[0-9]+\\.tmp)")
        private val legacyDirectory = Regex("new-zip-[0-9]+")
        private var appCache: OperationCache? = null

        @Synchronized
        fun get(cacheDir: File): OperationCache = appCache?.takeIf { it.cacheDir == cacheDir }
            ?: OperationCache(cacheDir).also { appCache = it }
    }
}
