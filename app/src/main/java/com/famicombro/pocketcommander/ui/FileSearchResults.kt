package com.famicombro.pocketcommander.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.famicombro.pocketcommander.R

@Composable
internal fun FileSearchResults(
    results: SearchSession.Results, blocked: Boolean, onOpen: (SearchMatch) -> Unit,
    onContext: (SearchMatch) -> Unit, onClose: () -> Unit
) {
    val list = rememberLazyListState()
    LaunchedEffect(results, list) {
        snapshotFlow {
            val layout = list.layoutInfo
            layout.visibleItemsInfo.count {
                it.offset >= layout.viewportStartOffset && it.offset + it.size <= layout.viewportEndOffset
            }.coerceAtLeast(1)
        }.collect { results.pageSize = it }
    }
    LaunchedEffect(results.cursor, results.matches.getOrNull(results.cursor)?.id, blocked) {
        if (blocked) return@LaunchedEffect
        val layout = list.layoutInfo
        val visible = layout.visibleItemsInfo.any {
            it.index == results.cursor && it.offset >= layout.viewportStartOffset &&
                it.offset + it.size <= layout.viewportEndOffset
        }
        if (results.matches.isNotEmpty() && !visible) {
            list.scrollToItem(results.cursor)
        }
    }
    val semantics = if (blocked) Modifier.clearAndSetSemantics { } else Modifier
    Column(semantics.fillMaxSize().padding(horizontal = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.browser_search_results), Modifier.weight(1f),
                style = MaterialTheme.typography.titleLarge)
            TextButton(onClick = onClose, enabled = !blocked) {
                Text(stringResource(if (results.searching) R.string.browser_search_cancel else R.string.browser_menu_back))
            }
        }
        Text(results.query, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (results.searching) LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 4.dp))
        Text(stringResource(R.string.browser_search_progress, results.visited, results.matches.size))
        if (results.unreadable > 0) Text(stringResource(R.string.browser_search_unreadable, results.unreadable))
        if (!results.searching && results.matches.isEmpty() && results.visited > results.unreadable) {
            Text(stringResource(R.string.browser_search_empty))
        }
        LazyColumn(Modifier.weight(1f), state = list, userScrollEnabled = !blocked) {
            itemsIndexed(results.matches, key = { _, match -> match.id }) { index, match ->
                val focused = index == results.cursor
                val checked = match.id in results.selectedIds
                val colors = MaterialTheme.colorScheme
                val label = stringResource(R.string.browser_select_item, match.item.name)
                Row(
                    Modifier.fillMaxWidth()
                        .background(if (focused) colors.secondaryContainer else colors.surface),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        Modifier.size(48.dp).combinedClickable(
                            enabled = !blocked, onLongClick = { onContext(match) },
                            onClick = { results.endSelectionHold(); results.toggle(match) }
                        ).semantics {
                            contentDescription = label
                            selected = checked
                        },
                        contentAlignment = Alignment.Center
                    ) {
                        EntryIcon(match.item.isDirectory, checked)
                    }
                    Column(
                        Modifier.weight(1f).heightIn(min = 48.dp).combinedClickable(
                            enabled = !blocked, onLongClick = { onContext(match) }, onClick = { onOpen(match) }
                        ).padding(horizontal = 4.dp, vertical = 4.dp)
                    ) {
                        Text(match.item.name, maxLines = 2, overflow = TextOverflow.Ellipsis,
                            color = if (focused) colors.onSecondaryContainer else colors.onSurface)
                        Text(locationLabel(match.parent), maxLines = 2, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (focused) colors.onSecondaryContainer else colors.onSurfaceVariant)
                    }
                }
            }
        }
    }
}
