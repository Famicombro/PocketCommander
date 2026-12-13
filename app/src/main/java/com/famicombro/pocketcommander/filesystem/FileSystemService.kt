package com.famicombro.pocketcommander.filesystem

import com.famicombro.pocketcommander.R.string as Msg
import com.famicombro.pocketcommander.appText

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.CancellationSignal
import android.os.Process
import android.provider.DocumentsContract
import android.util.Log
import androidx.core.database.getLongOrNull
import androidx.core.database.getStringOrNull
import com.famicombro.pocketcommander.model.DocumentResource
import com.famicombro.pocketcommander.model.FileItem
import com.famicombro.pocketcommander.model.LocalResource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes
import java.util.Locale
import kotlin.coroutines.resume

/**
 * Сервис для работы с файловой системой.
 */
class FileSystemService(private val context: Context) {
    
    companion object {
        private const val TAG = "FileSystemService"
    }
    
/**
 * Список локальных файлов в указанной директории.
 */
private suspend fun listLocalFiles(directoryPath: String, followLinks: Boolean): Result<List<FileItem>> {
    val directory = File(directoryPath)
    
    // Проверяем, существует ли каталог
    if (!directory.exists()) {
        return Result.failure(FileNotFoundException(appText(Msg.pc_folder_not_found)))
    }
    
    // Проверяем, является ли это директорией
    if (!directory.isDirectory) {
        return Result.failure(FileNotFoundException(appText(Msg.pc_not_a_folder)))
    }
    
    try {
        val files = directory.listFiles()
        
        // null означает ошибку чтения, а не пустой каталог.
        if (files == null) return Result.failure(if (directory.canRead())
            java.io.IOException(appText(Msg.pc_folder_read_error)) else SecurityException(appText(Msg.pc_folder_access_denied)))
        if (files.isEmpty()) {
            return Result.success(emptyList())
        }
        
        val fileItems = mutableListOf<FileItem>()
        
        val coroutineContext = currentCoroutineContext()
        for (file in files) {
            coroutineContext.ensureActive()
            val attributes = if (followLinks) null else try {
                Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            } catch (_: NoSuchFileException) {
                continue
            }
            if (attributes != null && !attributes.isDirectory && !attributes.isRegularFile) continue
            val isDirectory = attributes?.isDirectory ?: file.isDirectory
            val size = if (attributes != null) attributes.size().takeIf { attributes.isRegularFile }
                else if (file.isFile) file.length() else null
            val lastModified = attributes?.lastModifiedTime()?.toMillis() ?: file.lastModified()
            
            // Для файлов пробуем определить MIME тип по расширению
            val mimeType = getMimeType(file.name)
            
            val resource = LocalResource(
                id = file.absolutePath,
                name = file.name,
                isDirectory = isDirectory,
                mimeType = mimeType,
                size = size,
                lastModified = if (lastModified > 0) lastModified else null
            )
            
            fileItems.add(FileItem(resource))
        }
        
        return Result.success(fileItems)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.e(TAG, "Error reading local files in $directoryPath", e)
        return Result.failure(e)
    }
}

/** Reads a directory within a currently mounted shared volume. */
internal suspend fun listSharedDirectory(
    access: SharedStorageAccess,
    volume: SharedVolume,
    segments: List<String>,
    followLinks: Boolean = true
): Result<List<FileItem>> = withContext(Dispatchers.IO) {
    try {
        access.requireReadable(volume)
        val result = listLocalFiles(resolveWithinRoot(volume.root, segments, followLinks).path, followLinks)
        currentCoroutineContext().ensureActive()
        access.requireReadable(volume)
        result
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }
}

internal suspend fun listPrivateDirectory(segments: List<String>, followLinks: Boolean = true): Result<List<FileItem>> =
    withContext(Dispatchers.IO) {
        try {
            listLocalFiles(resolveWithinRoot(context.filesDir, segments, followLinks).path, followLinks)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

internal fun hasSafAccess(treeUri: Uri): Boolean =
    context.checkUriPermission(
        treeUri, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION
    ) == PackageManager.PERMISSION_GRANTED

internal suspend fun listSafDirectory(treeUri: Uri, documentId: String): Result<List<FileItem>> =
    withContext(Dispatchers.IO) {
        suspendCancellableCoroutine { continuation ->
            val signal = CancellationSignal()
            continuation.invokeOnCancellation { signal.cancel() }
            val result = listDocuments(treeUri, documentId, signal) {
                continuation.context.ensureActive()
            }
            continuation.resume(result)
        }
    }

private fun listDocuments(
    treeUri: Uri,
    documentId: String,
    signal: CancellationSignal,
    checkCancellation: () -> Unit
): Result<List<FileItem>> {
    return try {
        require(treeUri.scheme == "content" && DocumentsContract.isTreeUri(treeUri)) {
            appText(Msg.pc_invalid_document_tree_uri)
        }
        if (!hasSafAccess(treeUri)) throw SecurityException()
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, documentId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            DocumentsContract.Document.COLUMN_SIZE
        )
        val files = mutableListOf<FileItem>()
        val cursor = context.contentResolver.query(childrenUri, projection, null, null, null, signal)
            ?: throw java.io.IOException(appText(Msg.pc_could_not_read_folder))
        cursor.use {
            while (it.moveToNext()) {
                checkCancellation()
                val childId = it.getStringOrNull(0)
                    ?: throw java.io.IOException(appText(Msg.pc_provider_returned_no_document_id))
                val name = it.getStringOrNull(1)
                    ?: throw java.io.IOException(appText(Msg.pc_provider_returned_no_document_name))
                val mimeType = it.getStringOrNull(2)
                val isDirectory = mimeType == DocumentsContract.Document.MIME_TYPE_DIR
                val resourceUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId)
                files.add(FileItem(DocumentResource(
                    id = resourceUri.toString(),
                    documentId = childId,
                    name = name,
                    isDirectory = isDirectory,
                    mimeType = mimeType.takeUnless { isDirectory },
                    size = if (isDirectory) null else it.getLongOrNull(4)?.takeIf { value -> value >= 0 },
                    lastModified = it.getLongOrNull(3)?.takeIf { value -> value > 0 }
                )))
            }
            if (it.extras.getBoolean(DocumentsContract.EXTRA_LOADING, false)) {
                throw java.io.IOException(appText(Msg.pc_provider_is_still_loading_the_folder))
            }
            if (it.extras.getString(DocumentsContract.EXTRA_ERROR) != null) {
                throw java.io.IOException(appText(Msg.pc_saf_folder_read_error))
            }
        }
        checkCancellation()
        if (!hasSafAccess(treeUri)) throw SecurityException()
        Result.success(files.distinctBy { it.resource.id })
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        checkCancellation()
        Log.e(TAG, "Error reading documents", e)
        Result.failure(e)
    }
}

/**
 * Определяет MIME тип по расширению файла.
 */
private fun getMimeType(filename: String): String? {
    val extension = filename.substringAfterLast(".", "")
    return when (extension.lowercase()) {
        "txt" -> "text/plain"
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "gif" -> "image/gif"
        "pdf" -> "application/pdf"
        "doc", "docx" -> "application/msword"
        "xls", "xlsx" -> "application/vnd.ms-excel"
        "ppt", "pptx" -> "application/vnd.ms-powerpoint"
        "mp3" -> "audio/mpeg"
        "mp4" -> "video/mp4"
        else -> null
    }
}
}

/**
 * Форматирует размер файла в читаемый вид.
 */
internal fun formatFileSize(size: Long): String {
    val locale = com.famicombro.pocketcommander.AppLanguageSettings.resources?.configuration?.locales?.get(0)
        ?: Locale.getDefault()
    return when {
        size < 1024 -> "$size B"
        size < 1024 * 1024 -> "${String.format(locale, "%.1f", size.toDouble() / 1024)} KB"
        size < 1024 * 1024 * 1024 -> "${String.format(locale, "%.1f", size.toDouble() / (1024 * 1024))} MB"
        else -> "${String.format(locale, "%.1f", size.toDouble() / (1024 * 1024 * 1024))} GB"
    }
}

internal fun resolveWithinRoot(root: File, segments: List<String>, followLinks: Boolean = true): File {
    val boundary = root.toPath().toRealPath()
    var child = boundary
    for (segment in segments) {
        if (segment.isEmpty() || segment == "." || segment == ".." || segment.contains(File.separatorChar)) {
            throw SecurityException(appText(Msg.invalid_segment))
        }
        val next = child.resolve(segment)
        if (!followLinks && Files.isSymbolicLink(next)) throw SecurityException(appText(Msg.link_search))
        child = next.toRealPath()
        if (!followLinks && child != next) throw SecurityException(appText(Msg.directory_changed))
        if (!child.startsWith(boundary)) {
            throw SecurityException(appText(Msg.outside_root))
        }
    }
    return child.toFile()
}
