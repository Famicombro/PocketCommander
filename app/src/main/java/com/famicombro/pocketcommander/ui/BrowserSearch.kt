package com.famicombro.pocketcommander.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.TextFieldValue
import com.famicombro.pocketcommander.model.FileItem
import com.famicombro.pocketcommander.filesystem.OperationSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch

internal data class SearchMatch(val item: FileItem, val parent: BrowserLocation) {
    val id get() = item.resource.id
    fun source() = OperationSource(parent, item)
}

internal fun List<OperationSource>.withoutSelectedDescendants(): List<OperationSource> {
    fun key(location: BrowserLocation): Any = location.sharedOrigin() ?: if (location is BrowserLocation.Saf)
        location.treeUri to location.documentId else location
    val directories = mapNotNull { it.parent.child(it.item)?.let(::key) }.toHashSet()
    return distinctBy { it.item.resource.id }.filter { source ->
        generateSequence(source.parent) { it.parent() }.none { key(it) in directories }
    }
}

internal data class SearchBatch(
    val matches: List<SearchMatch>, val visited: Int, val unreadable: Int
)

internal fun searchFiles(
    root: BrowserLocation, query: String, recursive: Boolean,
    readDirectory: suspend (BrowserLocation) -> Result<List<FileItem>>
) = searchFiles(listOf(root), query, recursive, readDirectory)

internal fun searchFiles(
    roots: List<BrowserLocation>, query: String, recursive: Boolean,
    readDirectory: suspend (BrowserLocation) -> Result<List<FileItem>>
) = flow {
    val pending = ArrayDeque(roots.asReversed())
    val visitedLocations = hashSetOf<Any>()
    val seenMatches = hashSetOf<String>()
    val matches = mutableListOf<SearchMatch>()
    var visited = 0
    var unreadable = 0
    val term = query.trim()
    require(roots.isNotEmpty() && roots.none { it == BrowserLocation.Home || it == BrowserLocation.Volumes } && term.isNotEmpty())
    val extension = term.takeIf { it.startsWith("*.") && it.length > 2 }?.drop(1)

    suspend fun publish() {
        emit(SearchBatch(matches.toList(), visited, unreadable))
        matches.clear()
    }

    while (pending.isNotEmpty()) {
        currentCoroutineContext().ensureActive()
        val directory = pending.removeLast()
        val key = if (directory is BrowserLocation.Saf) directory.treeUri to directory.documentId else directory
        if (!visitedLocations.add(key)) continue
        visited++
        val result = try {
            readDirectory(directory)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Result.failure(error)
        }
        val error = result.exceptionOrNull()
        if (error is CancellationException) throw error
        if (error != null) unreadable++
        val items = result.getOrDefault(emptyList())
        val parent = (items as? RoutedFiles)?.parent ?: directory
        for (item in items) {
            currentCoroutineContext().ensureActive()
            val matchesQuery = if (extension == null) item.name.contains(term, ignoreCase = true)
                else !item.isDirectory && item.name.endsWith(extension, ignoreCase = true)
            if (matchesQuery && seenMatches.add(item.resource.id)) {
                matches.add(SearchMatch(item, parent))
                if (matches.size == 64) publish()
            }
            if (recursive) parent.child(item)?.let(pending::addLast)
        }
        if (visited % 16 == 0) publish()
    }
    publish()
}

internal sealed interface SearchSession {
    class Scope(val panel: PanelId) : SearchSession {
        var focusedId by mutableStateOf<String?>(null)
    }

    class Draft(val panel: PanelId, val roots: List<BrowserLocation>, val fromHome: Boolean = false) : SearchSession {
        var value by mutableStateOf(TextFieldValue())
        var recursive by mutableStateOf(false)
        var invalid by mutableStateOf(false)
        val navigation = InputNavigation()
    }

    class Results(
        val panel: PanelId, val roots: List<BrowserLocation>, val query: String,
        val recursive: Boolean, val fromHome: Boolean = false
    ) : SearchSession {
        constructor(panel: PanelId, root: BrowserLocation, query: String, recursive: Boolean) :
            this(panel, listOf(root), query, recursive)

        val matches = mutableStateListOf<SearchMatch>()
        var groups by mutableStateOf<GroupIndex?>(null)
            private set
        var visited by mutableIntStateOf(0)
        var unreadable by mutableIntStateOf(0)
        var searching by mutableStateOf(true)
        var cursor by mutableIntStateOf(0)
        var pageSize = 1
        var selectedIds by mutableStateOf<Set<String>>(emptySet())
            private set
        private var selectionHold: Boolean? = null

        fun move(delta: Int) {
            val next = nextCursorIndex(cursor, delta, matches.size) ?: return
            selectionHold?.let { select ->
                selectedIds = selectionThrough(selectedIds, cursor, next, select) { matches[it].id }
            }
            cursor = next
        }

        fun pointTo(match: SearchMatch) {
            val index = matches.indexOfFirst { it.id == match.id }
            if (index >= 0) cursor = index
        }

        fun toggle(match: SearchMatch) {
            pointTo(match)
            selectedIds = if (match.id in selectedIds) selectedIds - match.id else selectedIds + match.id
        }

        fun beginSelectionHold() {
            val match = matches.getOrNull(cursor) ?: return
            if (selectionHold != null) return
            selectionHold = match.id !in selectedIds
            toggle(match)
        }

        fun endSelectionHold() { selectionHold = null }

        fun selectAllFromHold() {
            if (selectionHold == null) return
            endSelectionHold()
            selectAll()
        }

        fun selectAll() { selectedIds = matches.mapTo(mutableSetOf()) { it.id } }

        fun clearSelection() { selectedIds = emptySet() }

        fun clearCopiedSelection(copied: Set<OperationSource>) {
            if (selectedIds.isEmpty()) return
            val sourceKeys = copied.mapTo(hashSetOf()) { it.parent to it.item.resource.id }
            val copiedIds = matches.asSequence().filter { it.id in selectedIds && (it.parent to it.id) in sourceKeys }
                .map { it.id }.toSet()
            selectedIds -= copiedIds
        }

        fun targets(): List<SearchMatch> =
            if (selectedIds.isEmpty()) listOfNotNull(matches.getOrNull(cursor))
            else matches.filter { it.id in selectedIds }

        fun anchors(): List<SearchMatch> {
            val cursorId = matches.getOrNull(cursor)?.id
            return matches.filter { it.id in selectedIds || it.id == cursorId }
        }

        fun replaceMatches(
            updated: List<SearchMatch>, renamed: Pair<String, String>?,
            relocated: Map<BrowserLocation, BrowserLocation> = emptyMap(),
            headings: GroupIndex? = null,
            indexes: Map<String, Int> = updated.mapIndexed { index, match -> match.id to index }.toMap()
        ) {
            endSelectionHold()
            val relocatedIds = if (relocated.isEmpty()) emptyMap() else {
                val byParentAndName = updated.groupBy { it.parent to it.item.name }
                anchors().mapNotNull { match ->
                    val parent = relocated[match.parent] ?: return@mapNotNull null
                    byParentAndName[parent to match.item.name]?.singleOrNull()?.let { match.id to it.id }
                }.toMap()
            }
            fun remap(id: String) = renamed?.takeIf { it.first == id }?.second ?: relocatedIds[id] ?: id
            groups = headings
            val oldIndex = cursor.coerceIn(0, matches.lastIndex.coerceAtLeast(0))
            val next = (oldIndex until matches.size).asSequence() + (oldIndex - 1 downTo 0).asSequence()
            cursor = next.firstNotNullOfOrNull { indexes[remap(matches[it].id)] }
                ?: oldIndex.coerceAtMost(updated.lastIndex.coerceAtLeast(0))
            selectedIds = selectedIds.map(::remap).filterTo(mutableSetOf()) { it in indexes }
            matches.clear()
            matches.addAll(updated)
        }
    }
}

internal class BrowserSearch(
    private val readDirectory: suspend (BrowserLocation) -> Result<List<FileItem>>,
    private val sortFor: (PanelId) -> PanelSort
) {
    var session by mutableStateOf<SearchSession?>(null)
        private set
    private var job: Job? = null

    fun open(panel: PanelId, root: BrowserLocation) {
        if (session != null) return
        when (root) {
            BrowserLocation.Home -> session = SearchSession.Scope(panel)
            BrowserLocation.Volumes -> Unit
            else -> session = SearchSession.Draft(panel, listOf(root))
        }
    }

    fun chooseScope(selection: SearchSession.Scope, roots: List<BrowserLocation.Shared>) {
        if (session === selection && roots.isNotEmpty()) session = SearchSession.Draft(selection.panel, roots, fromHome = true)
    }

    fun submit(draft: SearchSession.Draft, scope: CoroutineScope) {
        if (session !== draft) return
        val term = draft.value.text.trim()
        if (term.isEmpty()) {
            draft.invalid = true
            return
        }
        val results = SearchSession.Results(draft.panel, draft.roots, term, draft.recursive, draft.fromHome)
        session = results
        scan(results, scope, refresh = false)
    }

    fun anchoredLocations(): List<BrowserLocation> =
        (session as? SearchSession.Results)?.anchors().orEmpty().map { it.parent }

    fun refresh(scope: CoroutineScope, renamed: Pair<String, String>? = null,
        relocated: Map<BrowserLocation, BrowserLocation> = emptyMap()) {
        val results = session as? SearchSession.Results ?: return
        scan(results, scope, refresh = true, renamed = renamed, relocated = relocated)
    }

    private fun scan(
        results: SearchSession.Results, scope: CoroutineScope, refresh: Boolean,
        renamed: Pair<String, String>? = null, relocated: Map<BrowserLocation, BrowserLocation> = emptyMap()
    ) {
        job?.cancel()
        results.searching = true
        job = scope.launch {
            val refreshed = mutableListOf<SearchMatch>()
            searchFiles(results.roots, results.query, results.recursive, readDirectory).flowOn(Dispatchers.Default).collect { batch ->
                if (session !== results) return@collect
                if (refresh) refreshed.addAll(batch.matches) else results.matches.addAll(batch.matches)
                results.visited = batch.visited
                results.unreadable = batch.unreadable
            }
            val source = if (refresh) refreshed else results.matches.toList()
            val sort = sortFor(results.panel)
            // Keep streaming order across volumes and avoid rebuilding the default list.
            if (!refresh && sort == PanelSort()) {
                results.searching = false
                return@launch
            }
            val (order, indexes) = withContext(Dispatchers.Default) {
                val ordered = if (sort == PanelSort()) FileOrder(source) else sort.arrange(source) { it.item }
                ordered to buildMap(ordered.items.size) {
                    ordered.items.forEachIndexed { index, match -> put(match.id, index) }
                }
            }
            results.replaceMatches(order.items, renamed, relocated, order.groups, indexes)
            results.searching = false
        }
    }

    fun close() {
        job?.cancel()
        job = null
        session = null
    }
}
