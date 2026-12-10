package com.famicombro.pocketcommander.ui

import com.famicombro.pocketcommander.filesystem.formatFileSize
import com.famicombro.pocketcommander.model.FileItem
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class SelectionSummary(
    val files: Int,
    val folders: Int,
    val knownBytes: Long?,
    val unknownFiles: Int
)

/** Counts selected rows of a single directory without inspecting descendants. */
internal suspend fun summarizeSelection(items: List<FileItem>, selectedIds: Set<String>): SelectionSummary? {
    if (selectedIds.isEmpty()) return null
    val context = currentCoroutineContext()
    val counted = HashSet<String>()
    var files = 0
    var folders = 0
    var bytes: Long? = 0
    var unknown = 0
    for (item in items) {
        context.ensureActive()
        val id = item.resource.id
        if (id !in selectedIds || !counted.add(id)) continue
        if (item.isDirectory) {
            folders++
        } else {
            files++
            val size = item.size
            if (size == null || size < 0) {
                unknown++
            } else {
                bytes = bytes?.takeIf { it <= Long.MAX_VALUE - size }?.plus(size)
            }
        }
        if (counted.size == selectedIds.size) break
    }
    if (files == 0 && folders == 0) return null
    return SelectionSummary(files, folders, bytes, unknown)
}

private val shortDate = DateTimeFormatter.ofPattern("dd.MM.uuuu")

internal fun fileRowDetails(
    size: Long?, modified: Long?, showDates: Boolean, zone: ZoneId = ZoneId.systemDefault()
): String? {
    val formattedSize = size?.takeIf { it >= 0 }?.let(::formatFileSize)
    val date = modified?.takeIf { showDates && it > 0 }?.let {
        shortDate.format(Instant.ofEpochMilli(it).atZone(zone))
    }
    return if (formattedSize != null && date != null) "$formattedSize · $date" else formattedSize ?: date
}
