package com.famicombro.pocketcommander.filesystem

import android.content.Context
import android.net.Uri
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
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Сервис для работы с файловой системой.
 */
class FileSystemService(private val context: Context) {
    
    companion object {
        private const val TAG = "FileSystemService"
    }
    
    /**
     * Получает список файлов и каталогов в указанном пути.
     * Для локальных файлов использует java.io.File API.
     * Для SAF использует DocumentsContract.
     */
suspend fun listFiles(path: String): Result<List<FileItem>> = withContext(Dispatchers.IO) {
    return@withContext try {
        // Проверяем, является ли путь SAF-ресурсом (содержит content://)
        if (path.startsWith("content://")) {
            listDocuments(Uri.parse(path))
        } else {
            listLocalFiles(path)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.e(TAG, "Error listing files in $path", e)
        Result.failure(e)
    }
}

/**
 * Список локальных файлов в указанной директории.
 */
private suspend fun listLocalFiles(directoryPath: String): Result<List<FileItem>> {
    val directory = File(directoryPath)
    
    // Проверяем, существует ли каталог
    if (!directory.exists()) {
        return Result.failure(Exception("Directory does not exist: $directoryPath"))
    }
    
    // Проверяем, является ли это директорией
    if (!directory.isDirectory) {
        return Result.failure(Exception("$directoryPath is not a directory"))
    }
    
    try {
        val files = directory.listFiles()
        
        // null означает ошибку чтения, а не пустой каталог.
        if (files == null) {
            return Result.failure(java.io.IOException("Could not read directory: $directoryPath"))
        }
        if (files.isEmpty()) {
            return Result.success(emptyList())
        }
        
        val fileItems = mutableListOf<FileItem>()
        
        val coroutineContext = currentCoroutineContext()
        for (file in files) {
            coroutineContext.ensureActive()
            val size = if (file.isFile) file.length() else null
            val lastModified = file.lastModified()
            
            // Для файлов пробуем определить MIME тип по расширению
            val mimeType = getMimeType(file.name)
            
            val resource = LocalResource(
                id = file.absolutePath,
                name = file.name,
                isDirectory = file.isDirectory,
                mimeType = mimeType,
                size = size,
                lastModified = if (lastModified > 0) lastModified else null
            )
            
            fileItems.add(FileItem(resource))
        }
        
        // Сортируем: каталоги первыми, затем файлы, по имени
        return Result.success(fileItems.sortedWith(
            compareByDescending<FileItem> { it.resource.isDirectory }
                .thenBy { it.resource.name.lowercase() }
        ))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.e(TAG, "Error reading local files in $directoryPath", e)
        return Result.failure(e)
    }
}

/** Reads only the root of a currently mounted shared volume. */
internal suspend fun listSharedVolume(
    access: SharedStorageAccess,
    volume: SharedVolume
): Result<List<FileItem>> = withContext(Dispatchers.IO) {
    try {
        access.requireReadable(volume)
        val result = listLocalFiles(volume.root.absolutePath)
        currentCoroutineContext().ensureActive()
        access.requireReadable(volume)
        result
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }
}

/** Читает только непосредственных детей выбранного корня SAF. */
suspend fun listTree(treeUri: Uri): Result<List<FileItem>> = withContext(Dispatchers.IO) {
    listDocuments(treeUri)
}

private suspend fun listDocuments(treeUri: Uri): Result<List<FileItem>> {
    return try {
        require(treeUri.scheme == "content" && DocumentsContract.isTreeUri(treeUri)) {
            "Некорректный URI дерева документов"
        }
        val rootId = DocumentsContract.getTreeDocumentId(treeUri)
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, rootId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            DocumentsContract.Document.COLUMN_SIZE
        )
        val files = mutableListOf<FileItem>()
        val coroutineContext = currentCoroutineContext()
        val cursor = context.contentResolver.query(childrenUri, projection, null, null, null)
            ?: throw java.io.IOException("Не удалось прочитать каталог")
        cursor.use {
            while (it.moveToNext()) {
                coroutineContext.ensureActive()
                val documentId = it.getStringOrNull(0)
                    ?: throw java.io.IOException("Провайдер не вернул идентификатор документа")
                val name = it.getStringOrNull(1)
                    ?: throw java.io.IOException("Провайдер не вернул имя документа")
                val mimeType = it.getStringOrNull(2)
                val isDirectory = mimeType == DocumentsContract.Document.MIME_TYPE_DIR
                val resourceUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId)
                files.add(FileItem(DocumentResource(
                    id = resourceUri.toString(),
                    name = name,
                    isDirectory = isDirectory,
                    mimeType = mimeType.takeUnless { isDirectory },
                    size = if (isDirectory) null else it.getLongOrNull(4)?.takeIf { value -> value >= 0 },
                    lastModified = it.getLongOrNull(3)?.takeIf { value -> value > 0 }
                )))
            }
            if (it.extras.getBoolean(DocumentsContract.EXTRA_LOADING, false)) {
                throw java.io.IOException("Провайдер ещё загружает каталог. Повторите чтение.")
            }
        }
        Result.success(files.sortedWith(
            compareByDescending<FileItem> { it.isDirectory }
                .thenBy { it.name.lowercase() }
                .thenBy { it.name }
                .thenBy { it.resource.id }
        ))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.e(TAG, "Error reading documents", e)
        Result.failure(e)
    }
}

/**
 * Получает информацию о файле по его пути.
 */
suspend fun getFileItem(path: String): Result<FileItem> = withContext(Dispatchers.IO) {
    return@withContext try {
        if (path.startsWith("content://")) {
            // Для SAF используем DocumentsContract
            val uri = Uri.parse(path)
            val fileItem = getDocumentInfo(uri)
            fileItem?.let { Result.success(it) } ?: Result.failure(Exception("Could not get document info"))
        } else {
            // Для локальных файлов
            val file = File(path)
            if (file.exists()) {
                val size = if (file.isFile) file.length() else null
                val lastModified = file.lastModified()
                
                val mimeType = getMimeType(file.name)
                
                Result.success(FileItem(LocalResource(
                    id = path,
                    name = file.name,
                    isDirectory = file.isDirectory,
                    mimeType = mimeType,
                    size = size,
                    lastModified = if (lastModified > 0) lastModified else null
                )))
            } else {
                Result.failure(Exception("File does not exist: $path"))
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.e(TAG, "Error getting file info for $path", e)
        Result.failure(e)
    }
}

/**
 * Получает информацию о документе через DocumentsContract.
 */
private fun getDocumentInfo(uri: Uri): FileItem? {
    val projection = arrayOf(
        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        DocumentsContract.Document.COLUMN_MIME_TYPE,
        DocumentsContract.Document.COLUMN_SIZE,
        DocumentsContract.Document.COLUMN_LAST_MODIFIED
    )
    
    context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) {
            val id = cursor.getString(0)
            val name = cursor.getString(1)
            val mimeType = cursor.getStringOrNull(2)
            val size = cursor.getLongOrNull(3)
            val lastModified = cursor.getLongOrNull(4)
            
            return FileItem(DocumentResource(id, name, true, mimeType, size, lastModified))
        }
    }
    return null
}

/**
 * Получает родительский путь для указанного пути.
 */
fun getParentPath(path: String): String? {
    return if (path.startsWith("content://")) {
        // Для SAF путей - это сложнее, но можно попробовать
        val uri = Uri.parse(path)
        val documentId = uri.lastPathSegment
        if (!documentId.isNullOrEmpty() && documentId != "root") {
            // Возвращаем URI без последнего сегмента (если есть)
            return path.substringBeforeLast("/$documentId")
        }
        null
    } else {
        val file = File(path)
        return file.parentFile?.absolutePath
    }
}

/**
 * Форматирует размер файла в читаемый вид.
 */
fun formatFileSize(size: Long): String {
    return when {
        size < 1024 -> "$size B"
        size < 1024 * 1024 -> "${String.format("%.1f", size.toDouble() / 1024)} KB"
        size < 1024 * 1024 * 1024 -> "${String.format("%.1f", size.toDouble() / (1024 * 1024))} MB"
        else -> "${String.format("%.1f", size.toDouble() / (1024 * 1024 * 1024))} GB"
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
