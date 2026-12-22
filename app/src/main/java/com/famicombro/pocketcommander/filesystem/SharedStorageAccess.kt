package com.famicombro.pocketcommander.filesystem

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Process
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.Settings
import com.famicombro.pocketcommander.ui.BrowserLocation
import kotlinx.coroutines.CancellationException
import com.famicombro.pocketcommander.R
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class SharedVolume(
    val root: File,
    val label: String,
    val readOnly: Boolean,
    val primary: Boolean,
    val uuid: String? = null
) {
    fun matches(other: SharedVolume): Boolean = root == other.root && uuid == other.uuid
}

internal class VolumeUnavailableException : IOException()

internal enum class SharedAccessStatus {
    ALLOWED, PERMISSION_REQUIRED, LEGACY_UNAVAILABLE
}

internal class SharedStorageAccess(private val context: Context) {
    fun status(): SharedAccessStatus = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && Environment.isExternalStorageManager() ->
            SharedAccessStatus.ALLOWED
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> SharedAccessStatus.PERMISSION_REQUIRED
        Build.VERSION.SDK_INT == Build.VERSION_CODES.Q && !Environment.isExternalStorageLegacy() ->
            SharedAccessStatus.LEGACY_UNAVAILABLE
        context.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) ==
            PackageManager.PERMISSION_GRANTED -> SharedAccessStatus.ALLOWED
        else -> SharedAccessStatus.PERMISSION_REQUIRED
    }

    suspend fun selectedTree(result: Intent?, requireWrite: Boolean): BrowserLocation.Saf? =
        withContext(Dispatchers.IO) {
            val uri = result?.data ?: return@withContext null
            try {
                if (uri.scheme != "content" || uri.authority.isNullOrEmpty() ||
                    !DocumentsContract.isTreeUri(uri)) return@withContext null
                val root = DocumentsContract.getTreeDocumentId(uri)
                val grant = treeGrant(context.liveTreeModes(uri))
                if (grant == Grant.NONE || requireWrite && grant != Grant.READ_WRITE) return@withContext null
                context.persistTreeGrant(uri, result.flags)
                BrowserLocation.Saf(uri.toString(), root)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                logOperationFailure(FailureEvent.SELECT_TREE, error)
                null
            }
        }

    fun hasDestinationWriteAccess(location: BrowserLocation): Boolean =
        location !is BrowserLocation.Saf ||
            context.checkUriPermission(
                Uri.parse(location.treeUri), Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            ) == PackageManager.PERMISSION_GRANTED

    fun legacyWriteMissing(status: SharedAccessStatus?): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.R && status == SharedAccessStatus.ALLOWED &&
            context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED

    fun legacyPermissionRequest(alreadyRequested: Boolean): Array<String>? =
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R && !alreadyRequested)
            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE)
        else null

    fun fallbackSettingsIntent(): Intent? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
        else null

    fun settingsIntent(): Intent {
        val packageUri = Uri.fromParts("package", context.packageName, null)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, packageUri)
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri)
        }
    }

    suspend fun volumes(): List<SharedVolume> = withContext(Dispatchers.IO) {
        if (status() != SharedAccessStatus.ALLOWED) emptyList() else mountedVolumes()
    }

    fun requireReadable(volume: SharedVolume) {
        if (status() != SharedAccessStatus.ALLOWED) {
            throw SecurityException()
        }
        if (mountedVolumes().none { it.matches(volume) }) {
            throw VolumeUnavailableException()
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            !Environment.isExternalStorageManager(volume.root)
        ) {
            throw SecurityException()
        }
    }

    @Suppress("DEPRECATION")
    internal fun mountedVolumes(): List<SharedVolume> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val manager = context.getSystemService(StorageManager::class.java) ?: return emptyList()
            return manager.storageVolumes.mapNotNull { volume ->
                val root = volume.directory ?: return@mapNotNull null
                val state = volume.state
                if (!isMounted(state)) return@mapNotNull null
                SharedVolume(
                    root, volume.getDescription(context), state == Environment.MEDIA_MOUNTED_READ_ONLY,
                    volume.isPrimary, volume.uuid
                )
            }.distinctBy { it.root }
        }

        val root = Environment.getExternalStorageDirectory()
        val state = Environment.getExternalStorageState(root)
        if (!isMounted(state)) return emptyList()
        return listOf(
            SharedVolume(
                root,
                context.getString(R.string.primary_shared_storage),
                state == Environment.MEDIA_MOUNTED_READ_ONLY,
                primary = true
            )
        )
    }

    private fun isMounted(state: String): Boolean =
        state == Environment.MEDIA_MOUNTED || state == Environment.MEDIA_MOUNTED_READ_ONLY
}
