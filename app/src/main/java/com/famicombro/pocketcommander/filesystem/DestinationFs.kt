package com.famicombro.pocketcommander.filesystem

import android.os.Environment
import android.os.StatFs
import com.famicombro.pocketcommander.R.string as Msg
import com.famicombro.pocketcommander.appText
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException

internal const val FAT32_FILE_LIMIT = 4_294_967_295L

internal enum class DestinationFs {
    UNKNOWN, FAT, FAT32, EXFAT;

    fun checkSize(bytes: Long?) {
        if (this == FAT32 && bytes != null && bytes > FAT32_FILE_LIMIT)
            throw IOException(appText(Msg.fat32_size_limit))
    }

    fun checkName(name: String) {
        if (this == UNKNOWN) return
        val error = when {
            name.length > 255 -> Msg.fat_name_length
            name.endsWith('.') || name.endsWith(' ') -> Msg.fat_name_end
            name.any { it < ' ' || it in "\"*/:<>?\\|" } -> Msg.fat_name_character
            else -> return
        }
        throw IOException(appText(error))
    }

    companion object {
        // Linux vfat reports data clusters as f_blocks. FAT12/16 cannot exceed 0xfff4.
        fun classify(type: String?, blocks: Long? = null): DestinationFs = when (type) {
            "fat32" -> FAT32
            "exfat" -> EXFAT
            "vfat" -> if (blocks != null && blocks > 0xfff4L) FAT32 else FAT
            else -> UNKNOWN
        }
    }
}

// Read only the current mount namespace. FUSE, ambiguous mounts and inaccessible
// metadata give no evidence of the backing format. Never infer it from a UUID.
internal fun mountedType(lines: Sequence<String>, root: String): String? {
    val escaped = root.replace("\\", "\\134").replace(" ", "\\040")
        .replace("\t", "\\011").replace("\n", "\\012")
    var type: String? = null
    for (line in lines) {
        if (!line.contains(escaped)) continue
        if (line.split(' ', limit = 6).getOrNull(4) != escaped) continue
        if (type != null) return null
        type = line.substringAfter(" - ", "").substringBefore(' ')
    }
    return type
}

internal fun detectDestination(volume: SharedVolume): DestinationFs = try {
    if (volume.primary && Environment.isExternalStorageEmulated(volume.root)) DestinationFs.UNKNOWN
    else {
        val root = volume.root.canonicalPath
        val type = File("/proc/self/mountinfo").useLines { mountedType(it, root) }
        val blocks = if (type == "vfat") StatFs(root).blockCountLong else null
        DestinationFs.classify(type, blocks)
    }
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: IOException) {
    DestinationFs.UNKNOWN
} catch (_: SecurityException) {
    DestinationFs.UNKNOWN
} catch (_: IllegalArgumentException) {
    DestinationFs.UNKNOWN
}
