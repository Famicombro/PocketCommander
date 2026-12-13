package com.famicombro.pocketcommander.ui

import com.famicombro.pocketcommander.filesystem.SharedAccessStatus
import com.famicombro.pocketcommander.filesystem.SharedVolume
import com.famicombro.pocketcommander.filesystem.ReadMode
import com.famicombro.pocketcommander.filesystem.OperationSource
import com.famicombro.pocketcommander.model.DocumentResource
import com.famicombro.pocketcommander.model.FileItem

internal enum class PanelId(val number: Int) { FIRST(1), SECOND(2) }

internal enum class DisplayMode { AUTO, SINGLE, DUAL }

internal fun PanelState.canSelectByExtension(itemId: String?): Boolean =
    status == ReadStatus.READY &&
        (location is BrowserLocation.Shared || location is BrowserLocation.Saf || location is BrowserLocation.Private) &&
        files.firstOrNull { it.resource.id == itemId }?.fileExtension() != null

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
    val forwardHistory: List<BrowserVisit> = emptyList()
) {
    val location: BrowserLocation? get() = visit?.location

    fun navigate(target: BrowserLocation): PanelState {
        if (target == location) return this
        val previous = lastVisits[target] ?: history.lastOrNull { it.location == target }
        val current = savedVisit()
        return copy(
            visit = previous ?: BrowserVisit(target),
            history = (history + listOfNotNull(current)).takeLast(HISTORY_LIMIT - 1),
            forwardHistory = emptyList(),
            cursorId = previous?.cursorId,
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
            selectedIds = emptySet(),
            lastVisits = remember(current)
        )
    }

    private fun savedVisit(): BrowserVisit? {
        val current = visit ?: return null
        if (status == ReadStatus.LOADING) return current.copy(cursorId = cursorId)
        if (status != ReadStatus.READY) return current
        fun indexOf(key: String?): Int? {
            if (key == null || !key.startsWith("file:")) return null
            val id = key.removePrefix("file:")
            return files.indexOfFirst { it.resource.id == id }.takeIf { it >= 0 }
        }
        return current.copy(
            cursorId = cursorId,
            cursorIndex = indexOf(cursorId),
            scrollIndex = indexOf(current.position?.firstVisibleId)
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
            val id = key.removePrefix("file:")
            if (id != key && files.any { it.resource.id == id }) return key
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

    fun complete(expectedRequest: Long, items: List<FileItem>, readStatus: ReadStatus, showHidden: Boolean = true): PanelState {
        if (request != expectedRequest) return this
        val visible = items.visibleFiles(showHidden)
        val existing = if (selectedIds.isEmpty()) emptySet() else
            visible.asSequence().map { it.resource.id }.filter { it in selectedIds }.toSet()
        return copy(
            files = visible,
            unfilteredFiles = items,
            status = readStatus,
            selectedIds = if (readStatus == ReadStatus.READY) existing else emptySet()
        )
    }

    fun withHiddenVisibility(showHidden: Boolean): PanelState {
        val visible = unfilteredFiles.visibleFiles(showHidden)
        if (visible === files) return this
        val retained = if (showHidden || selectedIds.isEmpty()) selectedIds else
            visible.asSequence().map { it.resource.id }.filter(selectedIds::contains).toSet()
        val changed = copy(files = visible, selectedIds = retained)
        return if (showHidden || visible.size == files.size) changed else changed.restoreOperationPosition(this)
    }

    fun restoreOperationPosition(previous: PanelState): PanelState {
        if (previous.location != location || previous.status != ReadStatus.READY) return this
        val oldIds = previous.files.map { "file:${it.resource.id}" }
        val newIds = files.map { "file:${it.resource.id}" }
        val surviving = newIds.toHashSet()
        val parent = PanelEntry.Parent.id.takeIf { location?.parent() != null }

        fun resolve(anchor: String): String? {
            if (anchor == parent || anchor in surviving) return anchor
            val index = oldIds.indexOf(anchor)
            if (index < 0) return null
            for (i in index + 1 until oldIds.size) if (oldIds[i] in surviving) return oldIds[i]
            for (i in index - 1 downTo 0) if (oldIds[i] in surviving) return oldIds[i]
            return newIds.getOrNull(index.coerceAtMost(newIds.lastIndex)) ?: parent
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
        fun key(value: String?) = if (value == "file:$oldId") "file:$newId" else value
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
            selectedIds = if (location == parent && oldId in selectedIds) selectedIds - oldId + newId else selectedIds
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

internal fun List<FileItem>.visibleFiles(showHidden: Boolean): List<FileItem> =
    if (showHidden || none { it.name.startsWith('.') }) this else filterNot { it.name.startsWith('.') }
