package com.famicombro.pocketcommander.ui

import com.famicombro.pocketcommander.R
import com.famicombro.pocketcommander.model.FileItem
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

internal enum class FileGrouping(val title: Int) {
    NONE(R.string.group_none), TYPE(R.string.group_type), DATE(R.string.group_date), SIZE(R.string.group_size)
}

// Declaration order fixes the order of sections independently of row sorting.
internal enum class Bucket(val title: Int) {
    FOLDERS(R.string.group_folders), EXTENSION(0), NO_EXTENSION(R.string.group_no_extension),
    TODAY(R.string.group_today), YESTERDAY(R.string.group_yesterday),
    THIS_WEEK(R.string.group_this_week), LAST_WEEK(R.string.group_last_week),
    THIS_MONTH(R.string.group_this_month), EARLIER(R.string.group_earlier), UNKNOWN_DATE(R.string.group_unknown_date),
    EMPTY(R.string.group_empty), SMALL(R.string.group_small), KB(R.string.group_kb),
    MB(R.string.group_mb), LARGE(R.string.group_large), GB(R.string.group_gb), UNKNOWN_SIZE(R.string.group_unknown_size)
}

internal data class FileGroup(val bucket: Bucket, val extension: String = "")

internal class GroupClassifier(
    private val mode: FileGrouping,
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val today: LocalDate = LocalDate.now(zone)
) {
    private val yesterday = today.minusDays(1)
    private val monday = today.minusDays(today.dayOfWeek.value - 1L)
    private val lastMonday = monday.minusWeeks(1)
    private val month = today.withDayOfMonth(1)

    fun group(item: FileItem): FileGroup = when {
        mode == FileGrouping.DATE -> FileGroup(dateBucket(item.lastModified))
        item.isDirectory -> FileGroup(Bucket.FOLDERS)
        mode == FileGrouping.SIZE -> FileGroup(sizeBucket(item.size))
        else -> item.fileExtension()?.let { FileGroup(Bucket.EXTENSION, it.uppercase(Locale.ROOT)) }
            ?: FileGroup(Bucket.NO_EXTENSION)
    }

    private fun dateBucket(time: Long?): Bucket {
        if (time == null || time <= 0) return Bucket.UNKNOWN_DATE
        val date = Instant.ofEpochMilli(time).atZone(zone).toLocalDate()
        return when {
            date > today -> Bucket.UNKNOWN_DATE
            date == today -> Bucket.TODAY
            date == yesterday -> Bucket.YESTERDAY
            date >= monday -> Bucket.THIS_WEEK
            date >= lastMonday -> Bucket.LAST_WEEK
            date >= month -> Bucket.THIS_MONTH
            else -> Bucket.EARLIER
        }
    }

    private fun sizeBucket(bytes: Long?): Bucket = when {
        bytes == null || bytes < 0 -> Bucket.UNKNOWN_SIZE
        bytes == 0L -> Bucket.EMPTY
        bytes < 1024L -> Bucket.SMALL
        bytes < 1024L * 1024 -> Bucket.KB
        bytes < 100L * 1024 * 1024 -> Bucket.MB
        bytes < 1024L * 1024 * 1024 -> Bucket.LARGE
        else -> Bucket.GB
    }
}

internal class FileOrder<T>(val items: List<T>, val groups: GroupIndex? = null)

// Compare adjacent visible IDs so filtering hidden files cannot hide a heading.
internal class GroupIndex(private val byId: Map<String, FileGroup>) {
    fun header(id: String, previous: String?): FileGroup? =
        byId[id]?.takeIf { previous == null || byId[previous] != it }
}

internal fun <T> PanelSort.arrange(items: List<T>, file: (T) -> FileItem): FileOrder<T> {
    val comparator = Comparator<T> { a, b -> compareFiles(file(a), file(b)) }
    if (grouping == FileGrouping.NONE || items.isEmpty()) {
        return FileOrder(if (items.size < 2) items else items.sortedWith(comparator))
    }
    val classifier = GroupClassifier(grouping)
    val buckets = items.groupByTo(hashMapOf()) { classifier.group(file(it)) }
    val index = HashMap<String, FileGroup>(items.size)
    val ordered = ArrayList<T>(items.size)
    for (group in buckets.keys.sortedWith(compareBy({ it.bucket }, { it.extension }))) {
        val members = buckets.getValue(group)
        members.sortWith(comparator)
        for (member in members) {
            index[file(member).resource.id] = group
            ordered.add(member)
        }
    }
    return FileOrder(ordered, GroupIndex(index))
}
