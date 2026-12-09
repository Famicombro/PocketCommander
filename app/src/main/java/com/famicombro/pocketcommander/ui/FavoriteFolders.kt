package com.famicombro.pocketcommander.ui

import android.content.Context
import android.content.Intent
import android.os.Environment
import android.os.Build
import android.os.storage.StorageManager
import androidx.core.content.edit
import androidx.core.net.toUri
import com.famicombro.pocketcommander.filesystem.LocalOperationNode
import com.famicombro.pocketcommander.filesystem.OperationStorage
import com.famicombro.pocketcommander.filesystem.SharedStorageAccess
import com.famicombro.pocketcommander.filesystem.SharedVolume
import java.net.URI
import java.util.Base64
import java.nio.file.Files
import java.nio.file.AccessDeniedException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal sealed interface FavoriteTarget {
    data class Private(val segments: List<String>) : FavoriteTarget
    data class Shared(val volume: String, val segments: List<String>) : FavoriteTarget
    data class Saf(val tree: String, val root: String, val folders: List<SafFolder>) : FavoriteTarget

    fun identity(): Any = when (this) {
        is Saf -> {
            val authority = URI(tree).authority
            val id = folders.lastOrNull()?.id ?: root
            val volume = id.substringBefore(':').lowercase()
            val components = id.substringAfter(':', "").let { if (it.isEmpty()) emptyList() else it.split('/') }
            if (authority == "com.android.externalstorage.documents" && ':' in id && volume.isNotEmpty() &&
                components.none { it.isEmpty() || it == "." || it == ".." || '\\' in it }
            ) Shared(volume, components) else Triple("saf", authority, id)
        }
        else -> this
    }

    fun location(volumes: List<SharedVolume>): BrowserLocation? = when (this) {
        is Private -> BrowserLocation.Private(segments)
        is Shared -> volumes.firstOrNull { it.favoriteVolumeId() == volume }
            ?.let { BrowserLocation.Shared(it, segments) }
        is Saf -> BrowserLocation.Saf(tree, root, folders)
    }

    companion object {
        fun from(location: BrowserLocation?): FavoriteTarget? = when (location) {
            is BrowserLocation.Private -> Private(location.segments)
            is BrowserLocation.Shared -> location.volume.favoriteVolumeId()?.let { Shared(it, location.segments) }
            is BrowserLocation.Saf -> Saf(location.treeUri, location.rootId, location.folders)
            else -> null
        }
    }
}

private fun SharedVolume.favoriteVolumeId(): String? = if (primary) "primary" else uuid?.lowercase()

internal data class FavoriteFolder(val name: String, val target: FavoriteTarget)

internal class FavoriteAccess(private val context: Context) {
    private val storage = OperationStorage(context)
    private val shared = SharedStorageAccess(context)

    suspend fun add(store: FavoriteFolders, location: BrowserLocation, privateLabel: String): Boolean =
        withContext(Dispatchers.IO) {
            val target = requireNotNull(FavoriteTarget.from(location))
            val directory = readableDirectory(location)
            if (location is BrowserLocation.Saf) {
                try {
                    context.contentResolver.takePersistableUriPermission(
                        location.treeUri.toUri(), Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                } catch (_: SecurityException) {
                    // Some providers only grant access for the current session.
                } catch (_: UnsupportedOperationException) {
                    // The bookmark remains usable while the temporary grant is valid.
                } catch (_: IllegalArgumentException) {
                    // This provider does not support a persistable grant for the tree.
                }
            }
            val name = when (location) {
                is BrowserLocation.Private -> location.segments.lastOrNull() ?: privateLabel
                is BrowserLocation.Shared -> location.segments.lastOrNull() ?: location.volume.label
                else -> directory.name
            }
            store.add(FavoriteFolder(name, target))
        }

    suspend fun mountedVolumes(): List<SharedVolume> = try {
        shared.volumes()
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        emptyList()
    }

    suspend fun removableVolumes(): Pair<Boolean, List<FavoriteUsb>> = withContext(Dispatchers.IO) {
        try {
            val volumes = context.getSystemService(StorageManager::class.java)?.storageVolumes.orEmpty().filter { volume ->
                !volume.isPrimary && volume.isRemovable &&
                    volume.state in setOf(Environment.MEDIA_MOUNTED, Environment.MEDIA_MOUNTED_READ_ONLY)
            }
            val sd = volumes.any { isFavoriteSdLabel(it.getDescription(context)) }
            val usb = volumes.mapNotNull { volume ->
                val label = volume.getDescription(context)
                if (!isFavoriteUsbLabel(label)) return@mapNotNull null
                val id = volume.uuid?.lowercase() ?: if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    volume.directory?.path
                } else null
                FavoriteUsb(id ?: label, label)
            }
            sd to usb
        } catch (_: SecurityException) {
            false to emptyList()
        }
    }

    suspend fun resolve(target: FavoriteTarget, volumes: List<SharedVolume>): BrowserLocation? =
        target.location(volumes)?.let { resolveLocation(it) }

    suspend fun resolveLocation(location: BrowserLocation): BrowserLocation? =
        withContext(Dispatchers.IO) {
            try {
                readableDirectory(location)
                location
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                null
            }
        }

    private fun readableDirectory(location: BrowserLocation) = storage.directory(location).also {
        if (it is LocalOperationNode && !Files.isReadable(it.path)) throw AccessDeniedException(it.path.toString())
    }
}

internal class FavoriteFolders(initial: String, private val persist: (String) -> Unit) {
    private val state = MutableStateFlow(FavoriteCodec.decode(initial).distinctBy { it.target.identity() })
    val entries = state.asStateFlow()

    fun add(entry: FavoriteFolder): Boolean = edit { current ->
        if (entry.name.isBlank() || current.any { it.target.identity() == entry.target.identity() }) current
        else current + entry
    }

    fun rename(target: FavoriteTarget, name: String): Boolean = edit { current ->
        if (name.isBlank()) current else current.map { if (it.target == target) it.copy(name = name) else it }
    }

    fun remove(target: FavoriteTarget): Boolean = remove(setOf(target))

    fun remove(targets: Set<FavoriteTarget>): Boolean = edit { it.filterNot { row -> row.target in targets } }

    fun move(target: FavoriteTarget, delta: Int): Boolean = edit { current ->
        val from = current.indexOfFirst { it.target == target }
        val to = from + delta
        if (from !in current.indices || to !in current.indices || from == to) current
        else current.toMutableList().apply { add(to, removeAt(from)) }
    }

    @Synchronized
    private fun edit(transform: (List<FavoriteFolder>) -> List<FavoriteFolder>): Boolean {
        val before = state.value
        val after = transform(before)
        if (after == before) return false
        persist(FavoriteCodec.encode(after))
        state.value = after
        return true
    }

    companion object {
        private var instance: FavoriteFolders? = null

        @Synchronized
        fun get(context: Context): FavoriteFolders = instance ?: run {
            val prefs = context.applicationContext.getSharedPreferences("favorite_folders", Context.MODE_PRIVATE)
            FavoriteFolders(prefs.getString("entries_v1", "").orEmpty()) { encoded ->
                prefs.edit { putString("entries_v1", encoded) }
            }.also { instance = it }
        }
    }
}

private object FavoriteCodec {
    fun encode(entries: List<FavoriteFolder>): String = entries.joinToString("\n") { entry ->
        val fields = when (val target = entry.target) {
            is FavoriteTarget.Private -> listOf("private", entry.name) + target.segments
            is FavoriteTarget.Shared -> listOf("shared", entry.name, target.volume) + target.segments
            is FavoriteTarget.Saf -> listOf("saf", entry.name, target.tree, target.root) +
                target.folders.flatMap { listOf(it.id, it.name) }
        }
        fields.joinToString("\t") { Base64.getEncoder().encodeToString(it.toByteArray(Charsets.UTF_8)) }
    }

    fun decode(encoded: String): List<FavoriteFolder> = encoded.lineSequence().filter { it.isNotEmpty() }.mapNotNull { line ->
        try {
            val fields = line.split('\t').map { String(Base64.getDecoder().decode(it), Charsets.UTF_8) }
            val name = fields[1]
            val target = when (fields[0]) {
                "private" -> FavoriteTarget.Private(fields.drop(2))
                "shared" -> FavoriteTarget.Shared(fields[2], fields.drop(3))
                "saf" -> {
                    val tree = URI(fields[2])
                    require(tree.scheme == "content" && tree.authority != null)
                    FavoriteTarget.Saf(fields[2], fields[3], fields.drop(4).chunked(2).map { SafFolder(it[0], it[1]) })
                }
                else -> return@mapNotNull null
            }
            FavoriteFolder(name, target).takeIf { name.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }.toList()
}
