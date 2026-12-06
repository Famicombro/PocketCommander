package com.famicombro.pocketcommander.ui

import com.famicombro.pocketcommander.filesystem.SharedAccessStatus
import com.famicombro.pocketcommander.filesystem.SharedVolume
import com.famicombro.pocketcommander.model.DocumentResource
import com.famicombro.pocketcommander.model.FileItem

internal enum class PanelId(val number: Int) { FIRST(1), SECOND(2) }

internal enum class DisplayMode { AUTO, SINGLE, DUAL }

internal fun showTwoPanels(mode: DisplayMode, widthDp: Float, heightDp: Float): Boolean {
    val hasRoom = widthDp >= 648f && heightDp > 0f
    return hasRoom && when (mode) {
        DisplayMode.AUTO -> widthDp / heightDp >= 1.25f
        DisplayMode.SINGLE -> false
        DisplayMode.DUAL -> true
    }
}

internal data class SafFolder(val id: String, val name: String)

internal sealed interface BrowserLocation {
    data object Volumes : BrowserLocation
    data class Private(val segments: List<String> = emptyList()) : BrowserLocation
    data class Shared(val volume: SharedVolume, val segments: List<String> = emptyList()) : BrowserLocation
    data class Saf(
        val treeUri: String,
        val rootId: String,
        val folders: List<SafFolder> = emptyList()
    ) : BrowserLocation {
        val documentId: String get() = folders.lastOrNull()?.id ?: rootId
    }

    fun parent(): BrowserLocation? = when (this) {
        Volumes -> null
        is Private -> if (segments.isEmpty()) null else copy(segments = segments.dropLast(1))
        is Shared -> if (segments.isEmpty()) Volumes else copy(segments = segments.dropLast(1))
        is Saf -> if (folders.isEmpty()) null else copy(folders = folders.dropLast(1))
    }

    fun child(item: FileItem): BrowserLocation? {
        if (!item.isDirectory) return null
        return when (this) {
            Volumes -> null
            is Private -> copy(segments = segments + item.name)
            is Shared -> copy(segments = segments + item.name)
            is Saf -> {
                val id = (item.resource as? DocumentResource)?.documentId
                    ?: return null
                if (id == rootId || folders.any { it.id == id }) return null
                copy(folders = folders + SafFolder(id, item.name))
            }
        }
    }
}

internal data class ListPosition(val firstVisibleId: String, val offset: Int)

internal data class BrowserVisit(val location: BrowserLocation, val position: ListPosition? = null)

internal enum class ReadStatus { LOADING, READY, NO_ACCESS, UNAVAILABLE, ERROR }

internal data class PanelState(
    val visit: BrowserVisit? = null,
    val history: List<BrowserVisit> = emptyList(),
    val files: List<FileItem> = emptyList(),
    val status: ReadStatus = ReadStatus.LOADING,
    val request: Long = 0,
    val cursorId: String? = null,
    val selectedIds: Set<String> = emptySet()
) {
    val location: BrowserLocation? get() = visit?.location

    fun navigate(target: BrowserLocation): PanelState {
        val previous = history.lastOrNull { it.location == target }
        return copy(
            visit = previous ?: BrowserVisit(target),
            history = (history + listOfNotNull(visit)).takeLast(64),
            cursorId = null,
            selectedIds = emptySet()
        )
    }

    fun goBack(): PanelState? {
        val previous = history.lastOrNull() ?: return null
        return copy(visit = previous, history = history.dropLast(1), cursorId = null, selectedIds = emptySet())
    }

    fun complete(expectedRequest: Long, items: List<FileItem>, readStatus: ReadStatus): PanelState {
        if (request != expectedRequest) return this
        return copy(files = items, status = readStatus)
    }
}

internal data class BrowserState(
    val first: PanelState = PanelState(),
    val second: PanelState = PanelState(),
    val active: PanelId = PanelId.FIRST,
    val mode: DisplayMode = DisplayMode.AUTO,
    val access: SharedAccessStatus? = null,
    val volumes: List<SharedVolume> = emptyList(),
    val volumeStatus: ReadStatus = ReadStatus.LOADING
) {
    fun panel(id: PanelId): PanelState = if (id == PanelId.FIRST) first else second

    fun withPanel(id: PanelId, panel: PanelState): BrowserState =
        if (id == PanelId.FIRST) copy(first = panel) else copy(second = panel)
}
