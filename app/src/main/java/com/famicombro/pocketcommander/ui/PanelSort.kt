package com.famicombro.pocketcommander.ui

import android.content.Context
import androidx.core.content.edit
import com.famicombro.pocketcommander.model.FileItem

internal enum class SortKey { NAME, EXTENSION, SIZE, MODIFIED }

internal data class PanelSort(
    val key: SortKey = SortKey.NAME,
    val ascending: Boolean = true,
    val foldersFirst: Boolean = true,
    val grouping: FileGrouping = FileGrouping.NONE
) {
    fun order(items: List<FileItem>): List<FileItem> = arrange(items) { it }.items

    internal fun compareFiles(first: FileItem, second: FileItem): Int {
        val group = if (foldersFirst) second.isDirectory.compareTo(first.isDirectory) else 0
        if (group != 0) return group

        val primary = when (key) {
            SortKey.NAME -> directed(compareNatural(first.name, second.name))
            SortKey.EXTENSION -> compareKnown(first.extension(), second.extension(), ::compareNatural)
            SortKey.SIZE -> compareKnown(first.fileSize(), second.fileSize(), Long::compareTo)
            SortKey.MODIFIED -> compareKnown(first.lastModified, second.lastModified, Long::compareTo)
        }
        return when {
            primary != 0 -> primary
            key != SortKey.NAME -> compareByName(first, second)
            else -> compareStableId(first, second)
        }
    }

    private fun directed(comparison: Int): Int = if (ascending) comparison else -comparison

    private fun <T> compareKnown(first: T?, second: T?, compare: (T, T) -> Int): Int = when {
        first == null -> if (second == null) 0 else 1
        second == null -> -1
        else -> directed(compare(first, second))
    }

    fun encode(): String = "${key.name},$ascending,$foldersFirst,${grouping.name}"

    companion object {
        fun decode(value: String?): PanelSort {
            val fields = value?.split(',') ?: return PanelSort()
            return PanelSort(
                key = SortKey.entries.firstOrNull { it.name == fields.firstOrNull() } ?: SortKey.NAME,
                ascending = fields.getOrNull(1)?.toBooleanStrictOrNull() ?: true,
                foldersFirst = fields.getOrNull(2)?.toBooleanStrictOrNull() ?: true,
                grouping = FileGrouping.entries.firstOrNull { it.name == fields.getOrNull(3) } ?: FileGrouping.NONE
            )
        }
    }
}

internal class PanelSortPreferences(context: Context) {
    private val preferences = context.getSharedPreferences("browser_sort", Context.MODE_PRIVATE)

    fun readView(id: PanelId) = PanelView.decode(preferences.getString(PanelView.key(id), null))

    fun writeView(id: PanelId, view: PanelView) {
        preferences.edit { putString(PanelView.key(id), view.encode()) }
    }

    fun read(id: PanelId): PanelSort =
        preferences.getString("panel_${id.number}", null)?.let { PanelSort.decode(it) }
            ?: PanelSort(grouping = FileGrouping.TYPE)

    fun write(id: PanelId, sort: PanelSort) {
        preferences.edit { putString("panel_${id.number}", sort.encode()) }
    }
}

private fun FileItem.extension(): String? {
    if (isDirectory) return null
    val dot = name.lastIndexOf('.')
    return if (dot > 0 && dot < name.lastIndex) name.substring(dot + 1) else null
}

private fun FileItem.fileSize(): Long? = size?.takeUnless { isDirectory }

private fun compareByName(first: FileItem, second: FileItem): Int {
    val natural = compareNatural(first.name, second.name)
    return if (natural != 0) natural else compareStableId(first, second)
}

private fun compareStableId(first: FileItem, second: FileItem): Int {
    val exact = first.name.compareTo(second.name)
    return if (exact != 0) exact else first.resource.id.compareTo(second.resource.id)
}

private fun compareNatural(first: String, second: String): Int {
    var left = 0
    var right = 0
    while (left < first.length && right < second.length) {
        val a = first[left]
        val b = second[right]
        if (a in '0'..'9' && b in '0'..'9') {
            val leftEnd = first.endOfDigits(left)
            val rightEnd = second.endOfDigits(right)
            while (left < leftEnd && first[left] == '0') left++
            while (right < rightEnd && second[right] == '0') right++
            val length = (leftEnd - left).compareTo(rightEnd - right)
            if (length != 0) return length
            while (left < leftEnd) {
                val digit = first[left++].compareTo(second[right++])
                if (digit != 0) return digit
            }
        } else {
            val comparison = a.uppercaseChar().lowercaseChar().compareTo(b.uppercaseChar().lowercaseChar())
            if (comparison != 0) return comparison
            left++
            right++
        }
    }
    return (first.length - left).compareTo(second.length - right)
}

private fun String.endOfDigits(start: Int): Int {
    var end = start + 1
    while (end < length && this[end] in '0'..'9') end++
    return end
}
