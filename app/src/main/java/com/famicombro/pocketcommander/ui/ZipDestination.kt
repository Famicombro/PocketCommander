package com.famicombro.pocketcommander.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.famicombro.pocketcommander.filesystem.OperationSource
import com.famicombro.pocketcommander.filesystem.SharedVolume

internal enum class ZipDestinationChoice { BESIDE, OPPOSITE, PICK }

internal fun BrowserLocation?.zipWritableLocation(): BrowserLocation? = when (this) {
    null, BrowserLocation.Volumes, is BrowserLocation.Archive -> null
    is BrowserLocation.Shared -> takeUnless { volume.readOnly }
    else -> this
}

internal sealed interface ZipDestinationRow {
    data class Shortcut(val choice: ZipDestinationChoice, val location: BrowserLocation?) : ZipDestinationRow
    data class Folder(val location: BrowserLocation) : ZipDestinationRow
    data object ChooseCurrent : ZipDestinationRow
    data object OpenSaf : ZipDestinationRow
}

internal class ZipFolderPicker {
    var location by mutableStateOf<BrowserLocation?>(null)
    var status by mutableStateOf(ReadStatus.READY)
    var folders by mutableStateOf<List<BrowserLocation>>(emptyList())
    var safError by mutableStateOf(false)
    var pickingSaf = false

    fun parent(): BrowserLocation? = location?.parent()?.takeUnless { it == BrowserLocation.Volumes }
}

internal class ZipDestinationRequest(
    val archive: OperationSource,
    val selected: List<OperationSource>?,
    val separateFolder: Boolean,
    opposite: BrowserLocation?,
    preferOpposite: Boolean = false
) {
    val beside = archive.parent.zipWritableLocation()
    val other = opposite.zipWritableLocation()
    var picker by mutableStateOf<ZipFolderPicker?>(null)
    var cursor by mutableIntStateOf(if (preferOpposite && other != null) ZipDestinationChoice.OPPOSITE.ordinal else 0)

    fun rows(volumes: List<SharedVolume>): List<ZipDestinationRow> {
        val selector = picker
        if (selector == null) return listOf(
            ZipDestinationRow.Shortcut(ZipDestinationChoice.BESIDE, beside),
            ZipDestinationRow.Shortcut(ZipDestinationChoice.OPPOSITE, other),
            ZipDestinationRow.Shortcut(ZipDestinationChoice.PICK, null)
        )
        if (selector.location == null) {
            val roots = listOfNotNull(archive.parent, other, BrowserLocation.Private()) +
                volumes.map { BrowserLocation.Shared(it) }
            return roots.distinct().map { ZipDestinationRow.Folder(it) } + ZipDestinationRow.OpenSaf
        }
        return listOf(ZipDestinationRow.ChooseCurrent) + selector.folders.map { ZipDestinationRow.Folder(it) }
    }

    fun enabled(row: ZipDestinationRow): Boolean = when (row) {
        is ZipDestinationRow.Shortcut -> row.choice == ZipDestinationChoice.PICK || row.location != null
        ZipDestinationRow.ChooseCurrent -> picker?.status == ReadStatus.READY && picker?.location.zipWritableLocation() != null
        else -> true
    }

    fun move(delta: Int, rows: List<ZipDestinationRow>) {
        if (rows.isEmpty()) return
        var index = cursor.coerceIn(rows.indices)
        repeat(rows.size) {
            index = Math.floorMod(index + delta, rows.size)
            if (enabled(rows[index])) {
                cursor = index
                return
            }
        }
    }
}
