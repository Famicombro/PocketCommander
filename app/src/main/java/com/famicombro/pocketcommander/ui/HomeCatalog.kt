package com.famicombro.pocketcommander.ui

import android.os.Environment
import com.famicombro.pocketcommander.R
import com.famicombro.pocketcommander.appText
import com.famicombro.pocketcommander.filesystem.SharedVolume
import com.famicombro.pocketcommander.filesystem.formatFileSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal enum class HomeGroup(val title: Int) {
    DRIVES(R.string.home_drives), SYSTEM(R.string.home_system), FAVORITES(R.string.favorite_menu)
}

internal data class HomeEntry(
    val id: String, val group: HomeGroup, private val originalName: String, val icon: Int,
    val location: BrowserLocation?, val favorite: FavoriteTarget? = null, val primary: Boolean = false,
    private val label: Int? = null, private val space: Pair<Long, Long>? = null
) {
    val name: String get() = label?.let { appText(it) } ?: originalName
    val detail: String? get() = if (location == null) appText(R.string.favorite_unavailable)
        else space?.let { appText(R.string.home_space, formatFileSize(it.first), formatFileSize(it.second)) }
}

internal class HomeCatalog(private val access: FavoriteAccess) {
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
                add(volumeRow("primary", "", primary, primary = true, label = R.string.favorite_device))
                val sd = findFavoriteSdCard(volumes)
                if (sd != null || hasSd) add(volumeRow("sd", "", sd, label = R.string.favorite_sd))
                val other = volumes.filter { !it.primary && it != sd }
                for (volume in other) add(volumeRow("volume:${volume.favoriteUsbId()}", volume.label, volume))
                for (drive in favoriteUsbRows(other, usb)) {
                    if (other.none { it.favoriteUsbId() == drive.id }) add(volumeRow("volume:${drive.id}", drive.label, null))
                }
                if (primary != null) {
                    for (folder in systemFolders) {
                        val target = publicFolder(primary, folder.type) ?: continue
                        add(HomeEntry("system:${folder.type}", HomeGroup.SYSTEM, "", folder.icon, target, label = folder.label))
                    }
                }
                favorites.forEach { entry ->
                    val location = access.resolve(entry.target, volumes)
                    add(HomeEntry("favorite:${entry.target.identity()}", HomeGroup.FAVORITES, entry.name, R.drawable.ic_favorite_star,
                        location, favorite = entry.target))
                }
            }
        }

    private fun volumeRow(id: String, name: String, volume: SharedVolume?, primary: Boolean = false, label: Int? = null): HomeEntry {
        val space = if (volume == null) null else try {
            val total = volume.root.totalSpace
            if (total > 0) volume.root.usableSpace to total
            else null
        } catch (_: SecurityException) {
            null
        }
        return HomeEntry(id, HomeGroup.DRIVES, name, R.drawable.ic_toolbar_sources, volume?.let { BrowserLocation.Shared(it) },
            primary = primary, label = label, space = space)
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

}
