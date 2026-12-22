package com.famicombro.pocketcommander.ui

import com.famicombro.pocketcommander.filesystem.SharedAccessStatus
import com.famicombro.pocketcommander.filesystem.SharedVolume
import com.famicombro.pocketcommander.filesystem.ReadMode
import com.famicombro.pocketcommander.filesystem.OperationSource
import com.famicombro.pocketcommander.model.DocumentResource
import com.famicombro.pocketcommander.model.FileItem

internal enum class PanelId(val number: Int) { FIRST(1), SECOND(2) }

internal enum class DisplayMode { AUTO, SINGLE, DUAL }

internal fun PanelState.canSelectExtensionOf(item: FileItem?): Boolean =
    status == ReadStatus.READY &&
        (location is BrowserLocation.Shared || location is BrowserLocation.Saf || location is BrowserLocation.Private) &&
        item?.fileExtension() != null

internal fun FileItem.fileExtension(): String? {
    val dot = name.lastIndexOf('.')
    return if (!isDirectory && dot > 0 && dot < name.lastIndex) name.substring(dot + 1) else null
}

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
    data object Home : BrowserLocation
    data object Volumes : BrowserLocation
    data class Adb(val parts: List<String>, val mode: ReadMode = ReadMode.ADB, val origin: Shared? = null) : BrowserLocation {
        val atRoot get() = parts.size == if (mode == ReadMode.ADB) 1 else 0
    }
    data class Private(val segments: List<String> = emptyList()) : BrowserLocation
    data class Archive(val source: OperationSource, val segments: List<String> = emptyList()) : BrowserLocation
    data class Shared(val volume: SharedVolume, val segments: List<String> = emptyList()) : BrowserLocation
    data class Saf(
        val treeUri: String,
        val rootId: String,
        val folders: List<SafFolder> = emptyList(),
        val origin: Shared? = null
    ) : BrowserLocation {
        val documentId: String get() = folders.lastOrNull()?.id ?: rootId
    }

    fun parent(): BrowserLocation? = when (this) {
        Home, Volumes -> null
        is Adb -> origin?.parent() ?: if (atRoot) Home else copy(parts = parts.dropLast(1))
        is Private -> if (segments.isEmpty()) null else copy(segments = segments.dropLast(1))
        is Archive -> if (segments.isEmpty()) source.parent else copy(segments = segments.dropLast(1))
        is Shared -> if (segments.isEmpty()) Home else copy(segments = segments.dropLast(1))
        is Saf -> origin?.parent() ?: if (folders.isEmpty()) Home else copy(folders = folders.dropLast(1))
    }

    fun child(item: FileItem): BrowserLocation? {
        if (!item.isDirectory) return null
        return when (this) {
            Home, Volumes -> null
            is Adb -> origin?.child(item) ?: copy(parts = parts + item.name)
            is Private -> copy(segments = segments + item.name)
            is Archive -> copy(segments = segments + item.name)
            is Shared -> copy(segments = segments + item.name)
            is Saf -> {
                origin?.let { return it.child(item) }
                val id = (item.resource as? DocumentResource)?.documentId
                    ?: return null
                if (id == rootId || folders.any { it.id == id }) return null
                copy(folders = folders + SafFolder(id, item.name))
            }
        }
    }
}

internal fun BrowserLocation?.isHomeRoot(): Boolean =
    this is BrowserLocation.Shared && segments.isEmpty() || this is BrowserLocation.Saf && origin == null && folders.isEmpty() ||
        this is BrowserLocation.Adb && origin == null && atRoot

internal data class ListPosition(val firstVisibleId: String, val offset: Int)

internal data class BrowserVisit(
    val location: BrowserLocation,
    val position: ListPosition? = null,
    val cursorId: String? = null,
    val cursorIndex: Int? = null,
    val scrollIndex: Int? = null
)

private const val HISTORY_LIMIT = 50

internal enum class ReadStatus { LOADING, READY, NO_ACCESS, UNAVAILABLE, ERROR }

internal data class PanelState(
    val visit: BrowserVisit? = null,
    val history: List<BrowserVisit> = emptyList(),
    val files: List<FileItem> = emptyList(),
    val status: ReadStatus = ReadStatus.LOADING,
    val request: Long = 0,
    val cursorId: String? = null,
    val selectedIds: Set<String> = emptySet(),
    val sort: PanelSort = PanelSort(),
    val groups: GroupIndex? = null,
    private val lastVisits: Map<BrowserLocation, BrowserVisit> = emptyMap(),
    val unfilteredFiles: List<FileItem> = files,
    val forwardHistory: List<BrowserVisit> = emptyList(),
    val prepared: PreparedPanelFiles? = null
) {
    val location: BrowserLocation? get() = visit?.location

    fun preparedRows(): List<PanelEntry>? = prepared?.rows?.takeIf {
        status == ReadStatus.READY && prepared.files === files && prepared.location == location
    }

    private fun fileIndex(key: String?): Int? {
        if (key == null || !key.startsWith("file:")) return null
        val rows = preparedRows()
        val index = if (rows != null) {
            rows.cursorIndex(key) - if (rows.firstOrNull() == PanelEntry.Parent) 1 else 0
        } else {
            val id = key.removePrefix("file:")
            files.indexOfFirst { it.resource.id == id }
        }
        return index.takeIf { it >= 0 }
    }

    fun navigate(target: BrowserLocation): PanelState {
        if (target == location) return this
        val previous = lastVisits[target] ?: history.lastOrNull { it.location == target }
        val current = savedVisit()
        return copy(
            visit = previous ?: BrowserVisit(target),
            history = (history + listOfNotNull(current)).takeLast(HISTORY_LIMIT - 1),
            forwardHistory = emptyList(),
            cursorId = previous?.cursorId,
            status = ReadStatus.LOADING,
            files = emptyList(),
            unfilteredFiles = emptyList(),
            prepared = null,
            groups = null,
            selectedIds = emptySet(),
            lastVisits = remember(current)
        )
    }

    fun goBack(): PanelState? = stepHistory(forward = false, reuseLastVisit = true)

    fun stepHistory(forward: Boolean, reuseLastVisit: Boolean = false): PanelState? {
        val entry = (if (forward) forwardHistory.firstOrNull() else history.lastOrNull()) ?: return null
        val target = if (reuseLastVisit) lastVisits[entry.location] ?: entry else entry
        val current = savedVisit()
        return copy(
            visit = target,
            history = if (forward) history + listOfNotNull(current) else history.dropLast(1),
            forwardHistory = if (forward) forwardHistory.drop(1) else listOfNotNull(current) + forwardHistory,
            cursorId = target.cursorId,
            status = ReadStatus.LOADING,
            files = emptyList(),
            unfilteredFiles = emptyList(),
            prepared = null,
            groups = null,
            selectedIds = emptySet(),
            lastVisits = remember(current)
        )
    }

    private fun savedVisit(): BrowserVisit? {
        val current = visit ?: return null
        if (status == ReadStatus.LOADING) return current.copy(cursorId = cursorId)
        if (status != ReadStatus.READY) return current
        return current.copy(
            cursorId = cursorId,
            cursorIndex = fileIndex(cursorId),
            scrollIndex = fileIndex(current.position?.firstVisibleId)
        )
    }

    private fun remember(current: BrowserVisit?): Map<BrowserLocation, BrowserVisit> {
        if (current == null) return lastVisits
        val updated = (lastVisits - current.location) + (current.location to current)
        return if (updated.size > 64) updated - updated.keys.first() else updated
    }

    fun restoreHistoryPosition(): PanelState {
        val current = visit ?: return this
        val parent = PanelEntry.Parent.id.takeIf { current.location.parent() != null }
        fun resolve(key: String, index: Int?): String? {
            if (key == parent) return key
            if (fileIndex(key) != null) return key
            val nearest = index?.let { files.getOrNull(it.coerceAtMost(files.lastIndex)) }
            return nearest?.let { "file:${it.resource.id}" } ?: parent ?: files.firstOrNull()?.let { "file:${it.resource.id}" }
        }
        val position = current.position?.let { saved ->
            resolve(saved.firstVisibleId, current.scrollIndex)?.let { saved.copy(firstVisibleId = it) }
        }
        return copy(
            cursorId = current.cursorId?.let { resolve(it, current.cursorIndex) },
            visit = current.copy(position = position)
        )
    }

    fun complete(items: List<FileItem>, listing: PreparedPanelFiles, readStatus: ReadStatus, groups: GroupIndex?, checkpoint: () -> Unit): PanelState =
        copy(files = listing.files, unfilteredFiles = items, prepared = listing, status = readStatus, groups = groups,
            selectedIds = if (readStatus == ReadStatus.READY) visibleSelection(listing, checkpoint) else emptySet())

    fun withHiddenVisibility(showHidden: Boolean, listing: PreparedPanelFiles, checkpoint: () -> Unit): PanelState {
        if (listing.files === files) return this
        val changed = copy(files = listing.files, prepared = listing,
            selectedIds = if (showHidden) selectedIds else visibleSelection(listing, checkpoint))
        return if (showHidden || listing.files.size == files.size) changed else changed.restoreOperationPosition(this, checkpoint)
    }

    private fun visibleSelection(listing: PreparedPanelFiles, checkpoint: () -> Unit = {}): Set<String> {
        if (selectedIds.isEmpty()) return emptySet()
        val retained = mutableSetOf<String>()
        selectedIds.forEachIndexed { index, id ->
            if (index % 1024 == 0) checkpoint()
            if (listing.rows.fileById(id) != null) retained.add(id)
        }
        return retained
    }

    fun restoreOperationPosition(previous: PanelState, checkpoint: () -> Unit = {}): PanelState {
        if (previous.location != location || previous.status != ReadStatus.READY) return this
        val parent = PanelEntry.Parent.id.takeIf { location?.parent() != null }

        fun resolve(anchor: String): String? {
            if (anchor == parent || fileIndex(anchor) != null) return anchor
            val index = previous.fileIndex(anchor) ?: return null
            fun survivor(i: Int): String? {
                if (i % 1024 == 0) checkpoint()
                val key = "file:" + previous.files[i].resource.id
                return key.takeIf { fileIndex(it) != null }
            }
            for (i in index + 1 until previous.files.size) survivor(i)?.let { return it }
            for (i in index - 1 downTo 0) survivor(i)?.let { return it }
            return files.getOrNull(index.coerceAtMost(files.lastIndex))?.let { "file:" + it.resource.id } ?: parent
        }

        val oldPosition = previous.visit?.position
        val position = oldPosition?.let { old -> resolve(old.firstVisibleId)?.let { old.copy(firstVisibleId = it) } }
        return copy(cursorId = previous.cursorId?.let(::resolve), visit = visit?.copy(position = position))
    }

    fun remapAfterRename(
        parent: BrowserLocation,
        oldId: String,
        newId: String,
        locations: Map<BrowserLocation, BrowserLocation>
    ): PanelState {
        return remapRenames(parent, mapOf(oldId to newId), locations)
    }

    fun remapRenames(parent: BrowserLocation, ids: Map<String, String>, locations: Map<BrowserLocation, BrowserLocation>): PanelState {
        fun key(value: String?) = value?.let { key ->
            if (key.startsWith("file:")) ids[key.removePrefix("file:")]?.let { "file:$it" } ?: key else key
        }
        fun transform(value: BrowserVisit): BrowserVisit {
            val relocated = locations[value.location] ?: value.location
            if (value.location != parent) return value.copy(location = relocated)
            return value.copy(
                location = relocated,
                cursorId = key(value.cursorId),
                position = value.position?.let { it.copy(firstVisibleId = requireNotNull(key(it.firstVisibleId))) }
            )
        }
        return copy(
            visit = visit?.let(::transform),
            history = history.map(::transform),
            forwardHistory = forwardHistory.map(::transform),
            lastVisits = lastVisits.values.map(::transform).associateBy { it.location },
            cursorId = if (location == parent) key(cursorId) else cursorId,
            selectedIds = if (location == parent) selectedIds.mapTo(linkedSetOf()) { ids[it] ?: it } else selectedIds
        )
    }
}

internal data class BrowserState(
    val first: PanelState = PanelState(),
    val second: PanelState = PanelState(),
    val active: PanelId = PanelId.FIRST,
    val mode: DisplayMode = DisplayMode.AUTO,
    val access: SharedAccessStatus? = null,
    val volumes: List<SharedVolume> = emptyList(),
    val volumeStatus: ReadStatus = ReadStatus.LOADING,
    val showHiddenFiles: Boolean = false,
    val showDates: Boolean = false
) {
    fun panel(id: PanelId): PanelState = if (id == PanelId.FIRST) first else second

    fun withPanel(id: PanelId, panel: PanelState): BrowserState =
        if (id == PanelId.FIRST) copy(first = panel) else copy(second = panel)
}

internal data class BrowserPanelChrome(
    val location: BrowserLocation?, val status: ReadStatus, val sort: PanelSort, val hasHistory: Boolean
) {
    companion object {
        fun from(panel: PanelState) = BrowserPanelChrome(panel.location, panel.status, panel.sort, panel.history.isNotEmpty())
    }
}

internal data class BrowserChrome(
    val first: BrowserPanelChrome, val second: BrowserPanelChrome,
    val active: PanelId, val mode: DisplayMode, val access: SharedAccessStatus?,
    val volumes: List<SharedVolume>, val volumeStatus: ReadStatus,
    val showHiddenFiles: Boolean, val showDates: Boolean
) {
    fun panel(id: PanelId) = if (id == PanelId.FIRST) first else second

    companion object {
        fun from(state: BrowserState) = BrowserChrome(BrowserPanelChrome.from(state.first),
            BrowserPanelChrome.from(state.second), state.active, state.mode, state.access, state.volumes,
            state.volumeStatus, state.showHiddenFiles, state.showDates)
    }
}
