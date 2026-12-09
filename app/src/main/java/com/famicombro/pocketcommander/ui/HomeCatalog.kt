package com.famicombro.pocketcommander.ui

import android.content.Context
import android.os.Environment
import com.famicombro.pocketcommander.R
import com.famicombro.pocketcommander.filesystem.SharedVolume
import com.famicombro.pocketcommander.filesystem.formatFileSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal enum class HomeGroup(val title: Int) {
    DRIVES(R.string.home_drives), SYSTEM(R.string.home_system), FAVORITES(R.string.favorite_menu)
}

internal data class HomeEntry(
    val id: String, val group: HomeGroup, val name: String, val icon: Int,
    val location: BrowserLocation?, val detail: String? = null,
    val favorite: FavoriteTarget? = null, val primary: Boolean = false
)

internal class HomeCatalog(private val context: Context, private val access: FavoriteAccess) {
    private data class SystemFolder(val type: String, val label: Int, val icon: Int)

    private val systemFolders = listOf(
        SystemFolder(Environment.DIRECTORY_DOWNLOADS, R.string.home_downloads, R.drawable.ic_home_download),
        SystemFolder(Environment.DIRECTORY_DOCUMENTS, R.string.home_documents, R.drawable.ic_home_document),
        SystemFolder(Environment.DIRECTORY_PICTURES, R.string.home_pictures, R.drawable.ic_home_image),
        SystemFolder(Environment.DIRECTORY_MUSIC, R.string.home_music, R.drawable.ic_home_music),
        SystemFolder(Environment.DIRECTORY_MOVIES, R.string.home_movies, R.drawable.ic_home_movie)
    )

    suspend fun entries(volumes: List<SharedVolume>, favorites: List<FavoriteFolder>): List<HomeEntry> =
        withContext(Dispatchers.IO) {
            val primary = volumes.firstOrNull { it.primary }
            val (hasSd, usb) = access.removableVolumes()
            buildList {
                add(volumeRow("primary", context.getString(R.string.favorite_device), primary, primary = true))
                val sd = findFavoriteSdCard(volumes)
                if (sd != null || hasSd) add(volumeRow("sd", context.getString(R.string.favorite_sd), sd))
                val other = volumes.filter { !it.primary && it != sd }
                for (volume in other) add(volumeRow("volume:${volume.favoriteUsbId()}", volume.label, volume))
                for (drive in favoriteUsbRows(other, usb)) {
                    if (other.none { it.favoriteUsbId() == drive.id }) add(volumeRow("volume:${drive.id}", drive.label, null))
                }
                if (primary != null) {
                    for (folder in systemFolders) {
                        val target = publicFolder(primary, folder.type) ?: continue
                        add(HomeEntry("system:${folder.type}", HomeGroup.SYSTEM, context.getString(folder.label), folder.icon, target))
                    }
                }
                favorites.forEach { entry ->
                    val location = access.resolve(entry.target, volumes)
                    add(HomeEntry("favorite:${entry.target.identity()}", HomeGroup.FAVORITES, entry.name, R.drawable.ic_favorite_star,
                        location, detail = unavailable().takeIf { location == null }, favorite = entry.target))
                }
            }
        }

    private fun volumeRow(id: String, name: String, volume: SharedVolume?, primary: Boolean = false): HomeEntry {
        val detail = if (volume == null) unavailable() else try {
            val total = volume.root.totalSpace
            if (total > 0) context.getString(R.string.home_space, formatFileSize(volume.root.usableSpace), formatFileSize(total))
            else null
        } catch (_: SecurityException) {
            null
        }
        return HomeEntry(id, HomeGroup.DRIVES, name, R.drawable.ic_toolbar_sources, volume?.let { BrowserLocation.Shared(it) },
            detail, primary = primary)
    }

    @Suppress("DEPRECATION")
    private suspend fun publicFolder(volume: SharedVolume, type: String): BrowserLocation? {
        val segments = try {
            val root = volume.root.canonicalFile.toPath()
            val folder = Environment.getExternalStoragePublicDirectory(type).canonicalFile.toPath()
            if (folder == root || !folder.startsWith(root)) return null
            root.relativize(folder).map { it.toString() }
        } catch (_: java.io.IOException) { return null }
        catch (_: SecurityException) { return null }
        return access.resolveLocation(BrowserLocation.Shared(volume, segments))
    }

    private fun unavailable() = context.getString(R.string.favorite_unavailable)
}
