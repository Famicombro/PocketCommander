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
    fun key(location: BrowserLocation): Any = if (location is BrowserLocation.Saf)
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
) = flow {
    val pending = ArrayDeque<BrowserLocation>().apply { add(root) }
    val visitedLocations = hashSetOf<Any>()
    val matches = mutableListOf<SearchMatch>()
    var visited = 0
    var unreadable = 0
    val term = query.trim()
    require(root != BrowserLocation.Volumes && term.isNotEmpty())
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
        for (item in result.getOrDefault(emptyList())) {
            currentCoroutineContext().ensureActive()
            val matchesQuery = if (extension == null) item.name.contains(term, ignoreCase = true)
                else !item.isDirectory && item.name.endsWith(extension, ignoreCase = true)
            if (matchesQuery) {
                matches.add(SearchMatch(item, directory))
                if (matches.size == 64) publish()
            }
            if (recursive) directory.child(item)?.let(pending::addLast)
        }
        if (visited % 16 == 0) publish()
    }
    publish()
}

internal sealed interface SearchSession {
    class Draft(val panel: PanelId, val root: BrowserLocation) : SearchSession {
        var value by mutableStateOf(TextFieldValue())
        var recursive by mutableStateOf(false)
        var invalid by mutableStateOf(false)
        var confirmFocused by mutableStateOf(true)
    }

    class Results(val panel: PanelId, val root: BrowserLocation, val query: String, val recursive: Boolean) : SearchSession {
        val matches = mutableStateListOf<SearchMatch>()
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

        fun targets(): List<SearchMatch> =
            if (selectedIds.isEmpty()) listOfNotNull(matches.getOrNull(cursor))
            else matches.filter { it.id in selectedIds }

        fun anchors(): List<SearchMatch> {
            val cursorId = matches.getOrNull(cursor)?.id
            return matches.filter { it.id in selectedIds || it.id == cursorId }
        }

        fun replaceMatches(
            updated: List<SearchMatch>, renamed: Pair<String, String>?,
            relocated: Map<BrowserLocation, BrowserLocation> = emptyMap()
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
            val indexes = updated.mapIndexed { index, match -> match.id to index }.toMap()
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

internal class BrowserSearch(private val readDirectory: suspend (BrowserLocation) -> Result<List<FileItem>>) {
    var session by mutableStateOf<SearchSession?>(null)
        private set
    private var job: Job? = null

    fun open(panel: PanelId, root: BrowserLocation) {
        if (session == null && root != BrowserLocation.Volumes) session = SearchSession.Draft(panel, root)
    }

    fun submit(draft: SearchSession.Draft, scope: CoroutineScope) {
        if (session !== draft) return
        val term = draft.value.text.trim()
        if (term.isEmpty()) {
            draft.invalid = true
            return
        }
        val results = SearchSession.Results(draft.panel, draft.root, term, draft.recursive)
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
            val seen = hashSetOf<String>()
            val refreshed = mutableListOf<SearchMatch>()
            searchFiles(results.root, results.query, results.recursive, readDirectory).flowOn(Dispatchers.Default).collect { batch ->
                if (session !== results) return@collect
                val additions = batch.matches.filter { seen.add(it.id) }
                if (refresh) refreshed.addAll(additions) else results.matches.addAll(additions)
                results.visited = batch.visited
                results.unreadable = batch.unreadable
            }
            if (refresh) results.replaceMatches(refreshed, renamed, relocated)
            results.searching = false
        }
    }

    fun close() {
        job?.cancel()
        job = null
        session = null
    }
}
