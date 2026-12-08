package com.famicombro.pocketcommander.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.famicombro.pocketcommander.R

@Composable
internal fun ZipDestinationScreen(
    request: ZipDestinationRequest, rows: List<ZipDestinationRow>,
    onChoose: (ZipDestinationRow) -> Unit, onBack: () -> Unit
) {
    val picker = request.picker
    val list = rememberLazyListState()
    LaunchedEffect(request.cursor, picker?.location, rows.size) {
        val index = request.cursor
        if (index in rows.indices && list.layoutInfo.visibleItemsInfo.none { it.index == index }) list.scrollToItem(index)
    }
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onBack) { Text(stringResource(R.string.browser_menu_back)) }
                Text(stringResource(R.string.zip_extract_title), style = MaterialTheme.typography.titleLarge)
            }
            Text(request.archive.item.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(when {
                request.separateFolder -> stringResource(R.string.zip_extract_all_folder)
                request.selected == null -> stringResource(R.string.context_zip_all)
                request.selected.size == 1 -> request.selected.single().item.name
                else -> pluralStringResource(R.plurals.context_selected_count, request.selected.size, request.selected.size)
            }, style = MaterialTheme.typography.bodyMedium)
            if (picker != null) {
                Text(picker.location?.let { locationLabel(it) } ?: stringResource(R.string.browser_sources),
                    modifier = Modifier.padding(vertical = 6.dp), style = MaterialTheme.typography.titleMedium,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                when (picker.status) {
                    ReadStatus.LOADING -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    ReadStatus.ERROR -> Text(stringResource(R.string.browser_read_error))
                    ReadStatus.NO_ACCESS -> Text(stringResource(R.string.browser_directory_no_access))
                    else -> Unit
                }
                if (picker.safError) Text(stringResource(R.string.browser_saf_error))
            }
            LazyColumn(Modifier.weight(1f), state = list) {
                itemsIndexed(rows) { index, row ->
                    val enabled = request.enabled(row)
                    val focused = index == request.cursor
                    val scheme = MaterialTheme.colorScheme
                    val background = if (focused) scheme.secondaryContainer else scheme.surface
                    val ink = if (focused) scheme.onSecondaryContainer else scheme.onSurface
                    Surface(color = background) {
                        Column(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .selectable(selected = focused, enabled = enabled, role = Role.Button) { onChoose(row) }
                                .padding(horizontal = 12.dp, vertical = 7.dp),
                            verticalArrangement = Arrangement.Center
                        ) {
                            val label = when (row) {
                                is ZipDestinationRow.Shortcut -> stringResource(when (row.choice) {
                                    ZipDestinationChoice.BESIDE -> R.string.zip_extract_beside
                                    ZipDestinationChoice.OPPOSITE -> R.string.zip_extract_other
                                    ZipDestinationChoice.PICK -> R.string.zip_extract_pick
                                })
                                is ZipDestinationRow.Folder -> {
                                    val location = row.location
                                    if (location is BrowserLocation.Shared && location.segments.isEmpty()) location.volume.label
                                    else locationLabel(location)
                                }
                                ZipDestinationRow.ChooseCurrent -> stringResource(R.string.zip_extract_choose_current)
                                ZipDestinationRow.OpenSaf -> stringResource(R.string.zip_extract_open_saf)
                            }
                            Text(label, color = if (enabled) ink else ink.copy(alpha = 0.5f),
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (row is ZipDestinationRow.Shortcut && row.choice != ZipDestinationChoice.PICK) {
                                Text(row.location?.let { locationLabel(it) } ?: stringResource(R.string.zip_extract_unavailable),
                                    color = ink.copy(alpha = if (enabled) 0.85f else 0.5f),
                                    style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }
    }
}
