package com.famicombro.pocketcommander.ui

import com.famicombro.pocketcommander.ui.theme.pocketColors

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
    request: ZipDestinationRequest,
    onChoose: (ZipDestinationChoice) -> Unit, onBack: () -> Unit,
    onNavigation: (PocketListCursor?) -> Unit
) {
    val rows = ZipDestinationChoice.entries
    val list = rememberLazyListState()
    val navigation = rememberPocketListCursor(list, request.cursor)
    ReportPocketListCursor(navigation, onNavigation)
    Surface(Modifier.fillMaxSize().pocketEnter(PocketMotion.Screen)) {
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
            LazyColumn(Modifier.weight(1f).pocketEdge(navigation, pocketColors.cursor).pocketScrollIndicator(list, sideGutter = 4.dp), state = list) {
                itemsIndexed(rows, key = { _, row -> row.name }) { index, row ->
                    val enabled = request.enabled(row)
                    val focused = navigation.accepts(index)
                    val scheme = MaterialTheme.colorScheme
                    val ink = if (focused) pocketColors.onCursor else scheme.onSurface
                    Surface(color = androidx.compose.ui.graphics.Color.Transparent) {
                        Column(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .selectable(selected = focused, enabled = enabled, role = Role.Button) { onChoose(row) }
                                .padding(horizontal = 12.dp, vertical = 7.dp),
                            verticalArrangement = Arrangement.Center
                        ) {
                            val label = stringResource(when (row) {
                                ZipDestinationChoice.BESIDE -> R.string.zip_extract_beside
                                ZipDestinationChoice.OPPOSITE -> R.string.zip_extract_other
                                ZipDestinationChoice.PICK -> R.string.zip_extract_pick
                            })
                            Text(label, color = if (enabled) ink else ink.copy(alpha = 0.5f),
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (row != ZipDestinationChoice.PICK) {
                                Text(request.location(row)?.let { locationLabel(it) } ?: stringResource(R.string.zip_extract_unavailable),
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
