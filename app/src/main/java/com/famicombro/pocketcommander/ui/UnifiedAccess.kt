package com.famicombro.pocketcommander.ui

import com.famicombro.pocketcommander.R.string as Msg
import com.famicombro.pocketcommander.appText

import android.content.Context
import android.provider.DocumentsContract
import com.famicombro.pocketcommander.filesystem.*
import com.famicombro.pocketcommander.model.DocumentResource
import com.famicombro.pocketcommander.model.FileItem
import com.famicombro.pocketcommander.model.LocalResource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// Carry the actual parent of the returned IDs through both browser and search reads.
internal class RoutedFiles(val parent: BrowserLocation, val entries: List<FileItem>) : List<FileItem> by entries

internal fun BrowserLocation.sharedOrigin(): BrowserLocation.Shared? = when (this) {
    is BrowserLocation.Shared -> this
    is BrowserLocation.Adb -> origin
    is BrowserLocation.Saf -> origin
    else -> null
}

internal fun BrowserLocation.Shared.adbPath(): List<String>? =
    segments.drop(1).takeIf { volume.primary && segments.firstOrNull() == "Android" &&
        it.firstOrNull() in listOf("data", "obb") }

internal fun BrowserLocation.Shared.privilegedRoute(shizuku: ReadMode?, su: Boolean): BrowserLocation.Adb? {
    val adb = adbPath()
    if (adb != null && shizuku == ReadMode.ADB) return BrowserLocation.Adb(adb, ReadMode.ADB, this)
    val mode = when {
        shizuku == ReadMode.SHIZUKU_ROOT -> ReadMode.SHIZUKU_ROOT
        su -> ReadMode.SU
        else -> return null
    }
    val root = if (volume.primary) listOf("storage", "emulated", "0") else {
        val uuid = volume.uuid ?: return null
        if (volume.root.path != "/storage/$uuid") return null
        listOf("storage", uuid)
    }
    return BrowserLocation.Adb(root + segments, mode, this)
}

internal fun preferAlternate(direct: List<FileItem>?, alternate: List<FileItem>, limitedRoot: Boolean,
                             needsWrite: Boolean): Boolean {
    if (direct == null) return true
    if (direct.isEmpty()) return alternate.isNotEmpty() || needsWrite
    if (!limitedRoot && !needsWrite) return false
    val names = alternate.mapTo(hashSetOf()) { it.name }
    return (needsWrite || names.size > direct.size) && direct.all { it.name in names }
}

internal fun BrowserLocation.Saf.covers(target: BrowserLocation.Shared): Boolean {
    val authority = java.net.URI(treeUri).authority
    val address = externalDocumentAddress(authority, rootId) ?: return false
    val volume = if (target.volume.primary) "primary" else target.volume.uuid?.lowercase()
    return address.volume == volume && address.parts == target.segments.take(address.parts.size).map(String::lowercase)
}

internal class UnifiedAccess(private val context: Context, private val files: FileSystemService) {
    private suspend fun saf(target: BrowserLocation.Shared): BrowserLocation.Saf? {
        val volume = if (target.volume.primary) "primary" else target.volume.uuid?.lowercase() ?: return null
        for (grant in context.contentResolver.persistedUriPermissions) {
            val uri = grant.uri
            if (!grant.isReadPermission || !DocumentsContract.isTreeUri(uri) || !files.hasSafAccess(uri)) continue
            val root = DocumentsContract.getTreeDocumentId(uri)
            val address = externalDocumentAddress(uri.authority, root) ?: continue
            val names = target.segments
            if (address.volume != volume || names.take(address.parts.size).map(String::lowercase) != address.parts) continue
            var location = BrowserLocation.Saf(uri.toString(), root)
            for (index in address.parts.size until names.size) {
                val match = files.listSafDirectory(uri, location.documentId).getOrNull()?.singleOrNull {
                    val id = (it.resource as? DocumentResource)?.documentId
                    it.isDirectory && it.name == names[index] && id != null &&
                        externalDocumentAddress(uri.authority, id) == ExternalAddress(volume, names.take(index + 1).map(String::lowercase))
                } ?: break
                location = location.child(match) as? BrowserLocation.Saf ?: break
            }
            if (location.folders.size == names.size - address.parts.size) return location.copy(origin = target)
        }
        return null
    }

    suspend fun read(request: BrowserLocation, raw: suspend (BrowserLocation) -> Result<List<FileItem>>): Result<List<FileItem>> =
        withContext(Dispatchers.IO) {
            val target = request.sharedOrigin() ?: return@withContext raw(request)
            val direct = raw(target)
            val android = target.segments == listOf("Android")
            fun delivered(parent: BrowserLocation, items: List<FileItem>): Result<List<FileItem>> =
                Result.success(if (request == parent) items else RoutedFiles(parent, items))
            val ready = AdbSession.mode.value.takeIf { AdbSession.status.value == AdbStatus.READY }
            val su = RootSession.status.value == RootStatus.READY
            suspend fun alternative(path: BrowserLocation.Shared, accept: (List<FileItem>) -> Boolean): RoutedFiles? {
                val tree = try { saf(path) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
                if (tree != null) raw(tree).getOrNull()?.let {
                    if (accept(it)) return RoutedFiles(tree, it)
                }
                val route = path.privilegedRoute(ready, su) ?: return null
                // Never promote an existing ADB visit to a different authority.
                if (request is BrowserLocation.Adb && request.mode != route.mode) return null
                val items = raw(route).getOrNull() ?: return null
                return RoutedFiles(route, items).takeIf { accept(items) }
            }
            if (direct.exceptionOrNull() is VolumeUnavailableException) return@withContext direct
            val protected = target.adbPath()
            val limitedRoot = protected?.size == 1
            val needsWrite = protected != null && target.privilegedRoute(ready, su)?.let {
                writePermits.canWriteIn(it.mode, it.parts)
            } == true && !target.segments.fold(target.volume.root) { dir, name -> java.io.File(dir, name) }.canWrite()
            if (direct.isFailure || limitedRoot || needsWrite || protected != null && direct.getOrNull()?.isEmpty() == true) {
                alternative(target) { preferAlternate(direct.getOrNull(), it, limitedRoot, needsWrite) }
                    ?.let { return@withContext delivered(it.parent, it.entries) }
            }
            if (target.volume.primary && target.segments.isEmpty() && direct.isSuccess &&
                direct.getOrThrow().none { it.name == "Android" }) {
                val exists = listOf("data", "obb").any { name ->
                    alternative(target.copy(segments = listOf("Android", name))) { true } != null
                }
                if (exists) return@withContext delivered(target, direct.getOrThrow() +
                    FileItem(LocalResource("route:Android", "Android", true, null, null, null)))
            }
            if (android) {
                val items = direct.getOrNull().orEmpty().toMutableList()
                for (name in listOf("data", "obb")) {
                    if (items.any { it.name == name }) continue
                    val child = target.copy(segments = target.segments + name)
                    if (alternative(child) { true } != null)
                        items.add(FileItem(LocalResource("route:android/$name", name, true, null, null, null)))
                }
                if (items.isNotEmpty()) return@withContext delivered(target, items)
            }
            if (direct.isFailure && target.adbPath() != null && direct.exceptionOrNull() !is java.io.FileNotFoundException &&
                direct.exceptionOrNull() !is java.nio.file.NoSuchFileException)
                return@withContext Result.failure(SecurityException(appText(Msg.pc_folder_access_denied)))
            direct.map { if (request == target) it else RoutedFiles(target, it) }
        }
}
