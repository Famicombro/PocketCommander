package com.famicombro.pocketcommander.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.famicombro.pocketcommander.R
import com.famicombro.pocketcommander.filesystem.SharedVolume
import com.famicombro.pocketcommander.filesystem.formatFileSize
import com.famicombro.pocketcommander.model.FileItem

internal fun panelColor(id: PanelId): Color =
    if (id == PanelId.FIRST) Color(0xFF2979D1) else Color(0xFFD7474D)

@Composable
internal fun FilePanel(
    id: PanelId,
    state: PanelState,
    active: Boolean,
    volumes: List<SharedVolume>,
    volumeStatus: ReadStatus,
    legacyUnavailable: Boolean,
    onActivate: () -> Unit,
    onParent: () -> Unit,
    onDirectory: (FileItem) -> Unit,
    onVolume: (SharedVolume) -> Unit,
    onPosition: (BrowserLocation, Long, ListPosition) -> Unit,
    modifier: Modifier = Modifier
) {
    val location = state.location
    val isVolumes = location == BrowserLocation.Volumes
    val status = if (isVolumes) volumeStatus else state.status
    val parent = location?.parent() != null
    val keys = remember(parent, isVolumes, volumes, state.files) {
        buildList {
            if (parent) add("parent")
            if (isVolumes) volumes.forEach { add("volume:${it.root.path}") }
            else state.files.forEach { add("file:${it.resource.id}") }
        }
    }

    Column(
        modifier.fillMaxHeight()
            .border(if (active) 2.dp else 1.dp, panelColor(id))
            .padding(6.dp)
    ) {
        Row(
            Modifier.fillMaxWidth().clickable(onClick = onActivate).padding(vertical = 4.dp)
        ) {
            Text("№${id.number}  ", color = panelColor(id))
            Text(
                text = locationLabel(location),
                style = MaterialTheme.typography.titleSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }

        when (status) {
            ReadStatus.LOADING -> LinearProgressIndicator(Modifier.fillMaxWidth())
            ReadStatus.NO_ACCESS -> Text(
                stringResource(
                    if (legacyUnavailable && isVolumes) R.string.legacy_storage_unavailable
                    else if (isVolumes || location is BrowserLocation.Shared)
                        R.string.shared_storage_permission_required
                    else R.string.browser_directory_no_access
                )
            )
            ReadStatus.UNAVAILABLE -> Text(
                stringResource(
                    if (location is BrowserLocation.Shared) R.string.shared_volume_unavailable
                    else R.string.browser_directory_unavailable
                )
            )
            ReadStatus.ERROR -> Text(
                stringResource(if (isVolumes) R.string.storage_discovery_error else R.string.browser_read_error)
            )
            ReadStatus.READY -> Unit
        }
        if (status != ReadStatus.READY || location == null) {
            if (parent) BrowserRow("..", true, onClick = onParent)
            return
        }

        key(location, state.request) {
            val position = state.visit?.position
            val restoredIndex = remember(keys) { keys.indexOf(position?.firstVisibleId) }
            val listState = rememberLazyListState(
                initialFirstVisibleItemIndex = restoredIndex.coerceAtLeast(0),
                initialFirstVisibleItemScrollOffset = if (restoredIndex >= 0) position?.offset ?: 0 else 0
            )
            LaunchedEffect(listState, keys) {
                snapshotFlow {
                    keys.getOrNull(listState.firstVisibleItemIndex)?.let {
                        ListPosition(it, listState.firstVisibleItemScrollOffset)
                    }
                }.collect { position ->
                    if (position != null) onPosition(location, state.request, position)
                }
            }

            LazyColumn(state = listState) {
                if (parent) item(key = "parent") { BrowserRow("..", true, onClick = onParent) }
                if (isVolumes) {
                    itemsIndexed(volumes, key = { index, _ -> keys[index] }) { _, volume ->
                        val label = if (volume.readOnly) stringResource(R.string.read_only_volume, volume.label)
                        else volume.label
                        BrowserRow(label, true) { onVolume(volume) }
                    }
                    if (volumes.isEmpty()) item { BrowserRow(stringResource(R.string.no_shared_volumes)) }
                } else {
                    itemsIndexed(state.files, key = { index, _ -> keys[index + if (parent) 1 else 0] }) { _, file ->
                        val size = remember(file.size) { file.size?.let(::formatFileSize) }
                        BrowserRow(file.name, file.isDirectory, size) {
                            if (file.isDirectory) onDirectory(file) else onActivate()
                        }
                    }
                    if (state.files.isEmpty()) item { BrowserRow(stringResource(R.string.browser_empty)) }
                }
            }
        }
    }
}

@Composable
private fun locationLabel(location: BrowserLocation?): String = when (location) {
    null -> ""
    BrowserLocation.Volumes -> stringResource(R.string.shared_storage)
    is BrowserLocation.Private ->
        (listOf(stringResource(R.string.browser_private)) + location.segments).joinToString(" / ")
    is BrowserLocation.Shared -> (listOf(location.volume.root.path) + location.segments).joinToString("/")
    is BrowserLocation.Saf ->
        (listOf(stringResource(R.string.browser_saf_root)) + location.folders.map { it.name }).joinToString(" / ")
}

@Composable
private fun BrowserRow(
    title: String,
    directory: Boolean = false,
    details: String? = null,
    onClick: (() -> Unit)? = null
) {
    val row = Modifier.fillMaxWidth()
    Row(
        modifier = (if (onClick == null) row else row.clickable(onClick = onClick))
            .padding(horizontal = 4.dp, vertical = 7.dp)
    ) {
        Text(
            text = title,
            modifier = Modifier.weight(1f),
            style = if (directory) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (details != null) {
            Text(details, Modifier.padding(start = 4.dp), style = MaterialTheme.typography.bodySmall)
        }
    }
}
