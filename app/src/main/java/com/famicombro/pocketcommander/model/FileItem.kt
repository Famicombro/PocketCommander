package com.famicombro.pocketcommander.model

/**
 * Информация о файле или каталоге.
 */
data class FileItem(
    val resource: FileResource
) {
    /**
     * Отображаемое имя файла/каталога
     */
    val name: String get() = resource.name
    
    /**
     * Признак каталога
     */
    val isDirectory: Boolean get() = resource.isDirectory
    
    /**
     * Размер файла, допускающий null.
     */
    val size: Long? get() = resource.size
    
    /**
     * Время последнего изменения, допускающее null.
     */
    val lastModified: Long? get() = resource.lastModified
    
    /**
     * MIME type, если доступен.
     */
    val mimeType: String? get() = resource.mimeType
}