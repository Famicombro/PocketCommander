package com.famicombro.pocketcommander.model

/**
 * Идентификатор файлового ресурса.
 * Может быть локальным файлом или документом через SAF.
 */
sealed class FileResource {
    /**
     * Уникальный идентификатор ресурса
     */
    abstract val id: String
    
    /**
     * Отображаемое имя
     */
    abstract val name: String
    
    /**
     * Признак каталога
     */
    abstract val isDirectory: Boolean
    
    /**
     * MIME тип, если доступен
     */
    abstract val mimeType: String?
    
    /**
     * Размер файла в байтах или null для каталогов/неизвестных файлов
     */
    abstract val size: Long?
    
    /**
     * Время последнего изменения или null
     */
    abstract val lastModified: Long?
}

/**
 * Локальные файлы, доступные приложению через File API.
 */
data class LocalResource(
    override val id: String,
    override val name: String,
    override val isDirectory: Boolean,
    override val mimeType: String?,
    override val size: Long?,
    override val lastModified: Long?
) : FileResource()

/**
 * Документы и каталоги через SAF (Storage Access Framework).
 */
data class DocumentResource(
    override val id: String,
    override val name: String,
    override val isDirectory: Boolean,
    override val mimeType: String?,
    override val size: Long?,
    override val lastModified: Long?,
    val documentId: String? = null
) : FileResource()