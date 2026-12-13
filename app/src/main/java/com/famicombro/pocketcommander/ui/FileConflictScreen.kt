package com.famicombro.pocketcommander.ui

import com.famicombro.pocketcommander.R.string as Msg
import com.famicombro.pocketcommander.appText

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.famicombro.pocketcommander.filesystem.ConflictChoice
import com.famicombro.pocketcommander.filesystem.ConflictItem
import com.famicombro.pocketcommander.filesystem.TransferConflict
import com.famicombro.pocketcommander.filesystem.formatFileSize
import com.famicombro.pocketcommander.input.AndroidInputAdapter
import com.famicombro.pocketcommander.input.InputAction
import com.famicombro.pocketcommander.input.isBindableKey
import kotlinx.coroutines.CompletableDeferred

internal data class ConflictAnswer(val choice: ConflictChoice, val applyToAll: Boolean)

internal class FileConflict(
    val details: TransferConflict,
    val source: BrowserLocation,
    val destination: BrowserLocation
) {
    val answer = CompletableDeferred<ConflictAnswer>()
    val choices = ConflictChoice.entries.filter {
        when (it) {
            ConflictChoice.REPLACE -> details.canReplace
            ConflictChoice.MERGE -> details.canMerge
            else -> true
        }
    }
    val displayedChoices = ConflictChoice.entries.filter { it != ConflictChoice.MERGE || details.canMerge }
    fun displayedIndex() = displayedChoices.indexOf(selected) + 1
    var selected by mutableStateOf(if (details.sameObject) ConflictChoice.KEEP_BOTH else ConflictChoice.SKIP)
        private set
    var applyToAll by mutableStateOf(false)
    var navigated by mutableStateOf(false)
        private set

    fun move(delta: Int) {
        navigated = true
        selected = choices[Math.floorMod(choices.indexOf(selected) + delta, choices.size)]
    }

    fun choose(choice: ConflictChoice) {
        if (choice in choices) answer.complete(ConflictAnswer(choice, applyToAll))
    }
}

@Composable
internal fun FileConflictScreen(conflict: FileConflict, input: AndroidInputAdapter, onCancel: () -> Unit,
    onNavigation: (PocketListCursor?) -> Unit) {
    val focus = remember { FocusRequester() }
    val list = rememberLazyListState()
    val navigation = rememberPocketListCursor(list, conflict.displayedIndex(), automatic = conflict.navigated, firstRow = 1)
    ReportPocketListCursor(navigation, onNavigation)
    LaunchedEffect(focus) { focus.requestFocus() }
    val active = input.activeInput
    val up = bindingName(input.layout, active?.profile, active?.keyboard == true, InputAction.MOVE_UP)
    val down = bindingName(input.layout, active?.profile, active?.keyboard == true, InputAction.MOVE_DOWN)
    val open = bindingName(input.layout, active?.profile, active?.keyboard == true, InputAction.OPEN)
    val back = bindingName(input.layout, active?.profile, active?.keyboard == true, InputAction.BACK)
    val select = bindingName(input.layout, active?.profile, active?.keyboard == true, InputAction.SELECT)
    Surface(
        Modifier.fillMaxSize().pocketEnter(PocketMotion.Dialog).focusRequester(focus)
            .onPreviewKeyEvent { isBindableKey(it.nativeKeyEvent.keyCode) }
            .focusable()
    ) {
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp)
            .pocketEdge(navigation, MaterialTheme.colorScheme.secondaryContainer, radius = 50.dp).pocketScrollIndicator(list, sideGutter = 4.dp), state = list) {
            item("details") {
            Text(appText(Msg.pc_name_conflict), style = MaterialTheme.typography.titleLarge)
            ConflictDetails(appText(Msg.pc_source), conflict.details.source, conflict.source, conflict.details.sourceFolders)
            ConflictDetails(appText(Msg.pc_destination), conflict.details.existing, conflict.destination, conflict.details.destinationFolders)
            Text(appText(Msg.pc_select_confirm_cancel, up, down, open, back),
                style = MaterialTheme.typography.bodySmall)
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .toggleable(conflict.applyToAll, role = Role.Checkbox) { conflict.applyToAll = it },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Checkbox(checked = conflict.applyToAll, onCheckedChange = null)
                Spacer(Modifier.width(8.dp))
                Text(appText(Msg.pc_apply_to_all, select), modifier = Modifier.weight(1f))
            }
            }
            itemsIndexed(conflict.displayedChoices, key = { _, choice -> choice.name }) { index, choice ->
                val focused = navigation.accepts(index + 1)
                TextButton(
                    onClick = { if (choice == ConflictChoice.CANCEL) onCancel() else conflict.choose(choice) },
                    enabled = choice in conflict.choices,
                    modifier = Modifier.fillMaxWidth(),
                    colors = if (focused) ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                    ) else ButtonDefaults.textButtonColors()
                ) {
                    Text(when (choice) {
                        ConflictChoice.REPLACE -> appText(Msg.pc_replace)
                        ConflictChoice.MERGE -> appText(Msg.pc_merge_folders)
                        ConflictChoice.KEEP_BOTH -> if (conflict.source is BrowserLocation.Archive &&
                            conflict.details.source.isDirectory && conflict.details.existing.isDirectory
                        ) appText(Msg.pc_keep_both) else appText(Msg.pc_keep_both_detail)
                        ConflictChoice.SKIP -> appText(Msg.pc_skip)
                        ConflictChoice.CANCEL -> input.cancelLabel()
                    })
                }
            }
        }
    }
}

@Composable
private fun ConflictDetails(title: String, item: ConflictItem, location: BrowserLocation, folders: List<String>) {
    val date = remember(item.modified) { item.modified?.let { displayDate(it) } }
    Column(Modifier.padding(vertical = 6.dp)) {
        Text(title, style = MaterialTheme.typography.labelLarge)
        Text(item.name, style = MaterialTheme.typography.bodyLarge)
        Text((listOf(locationLabel(location)) + folders).joinToString(" / "), style = MaterialTheme.typography.bodyMedium)
        Text(appText(Msg.pc_size_detail, item.size?.let(::formatFileSize) ?: appText(Msg.pc_unavailable_detail)), style = MaterialTheme.typography.bodySmall)
        Text(appText(Msg.pc_modified_detail, date ?: appText(Msg.pc_date_unavailable)), style = MaterialTheme.typography.bodySmall)
    }
}
