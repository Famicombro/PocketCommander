package com.famicombro.pocketcommander.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.famicombro.pocketcommander.filesystem.OperationSource

internal enum class ZipDestinationChoice { BESIDE, OPPOSITE, PICK }

internal fun BrowserLocation?.zipWritableLocation(): BrowserLocation? = when (this) {
    null, BrowserLocation.Home, BrowserLocation.Volumes, is BrowserLocation.Archive, is BrowserLocation.Adb -> null
    is BrowserLocation.Shared -> takeUnless { volume.readOnly }
    else -> this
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
    var browsing by mutableStateOf(false)
    var cursor by mutableIntStateOf(if (preferOpposite && other != null) ZipDestinationChoice.OPPOSITE.ordinal else 0)

    fun location(choice: ZipDestinationChoice): BrowserLocation? = when (choice) {
        ZipDestinationChoice.BESIDE -> beside
        ZipDestinationChoice.OPPOSITE -> other
        ZipDestinationChoice.PICK -> null
    }

    fun enabled(choice: ZipDestinationChoice) = choice == ZipDestinationChoice.PICK || location(choice) != null

    fun move(delta: Int) {
        val choices = ZipDestinationChoice.entries
        var index = cursor
        repeat(choices.size) {
            index = Math.floorMod(index + delta, choices.size)
            if (enabled(choices[index])) {
                cursor = index
                return
            }
        }
    }
}
