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
internal suspend fun summarizeSelection(
    items: List<FileItem>, selectedIds: Set<String>, lookup: ((String) -> FileItem?)? = null
): SelectionSummary? {
    if (selectedIds.isEmpty()) return null
    val context = currentCoroutineContext()
    val selected = if (lookup != null) selectedIds.asSequence().mapNotNull { id ->
        context.ensureActive()
        lookup(id)
    } else {
        val counted = HashSet<String>()
        items.asSequence().filter {
            context.ensureActive()
            val id = it.resource.id
            id in selectedIds && counted.add(id)
        }.take(selectedIds.size)
    }
    var files = 0
    var folders = 0
    var bytes: Long? = 0
    var unknown = 0
    for (item in selected) {
        context.ensureActive()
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
    }
    if (files == 0 && folders == 0) return null
    return SelectionSummary(files, folders, bytes, unknown)
}

private val shortDate = DateTimeFormatter.ofPattern("HH.mm dd.MM.yy", java.util.Locale.ROOT)

internal fun displayDate(timestamp: Long, zone: ZoneId = ZoneId.systemDefault()): String =
    shortDate.format(Instant.ofEpochMilli(timestamp).atZone(zone))

internal fun fileRowDetails(
    item: FileItem, showDates: Boolean, zone: ZoneId = ZoneId.systemDefault()
): String {
    val date = item.lastModified?.takeIf { showDates && it > 0 }?.let {
        displayDate(it, zone)
    } ?: "—"
    if (item.isDirectory) return date
    val size = item.size?.takeIf { it >= 0 }?.let(::formatFileSize) ?: "—"
    return if (showDates) "$size · $date" else size
}
