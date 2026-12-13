package com.famicombro.pocketcommander.ui

import com.famicombro.pocketcommander.R.string as Msg
import com.famicombro.pocketcommander.appText

import android.widget.Toast
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.famicombro.pocketcommander.R
import com.famicombro.pocketcommander.input.AndroidInputAdapter
import com.famicombro.pocketcommander.input.InputAction
import com.famicombro.pocketcommander.input.InputMode
import com.famicombro.pocketcommander.filesystem.SharedAccessStatus
import com.famicombro.pocketcommander.model.FileItem
import com.famicombro.pocketcommander.model.LocalResource

internal enum class PracticeFolder(val title: Int) {
    GAMES(Msg.pc_games), DOCUMENTS(Msg.pc_documents), EMPTY(Msg.pc_empty_folder)
}

/** Both roots and all metadata exist only in memory. */
internal fun practiceDirectory(location: BrowserLocation): Result<List<FileItem>> {
    val directory = location as? BrowserLocation.Private
        ?: return Result.failure(IllegalArgumentException(appText(Msg.practice_only)))
    val prefix = directory.segments.joinToString("/")
    val directories = if (directory.segments.size < 3) PracticeFolder.entries else emptyList()
    return Result.success(if (directory.segments.lastOrNull() == PracticeFolder.EMPTY.name) emptyList() else buildList {
        directories.forEach { add(FileItem(LocalResource("$prefix/${it.name}", appText(it.title), true, null, null, null))) }
        for (index in 1..36) {
            add(FileItem(LocalResource("${prefix}/test-${index}", appText(Msg.pc_example_txt, index), false, "text/plain", 128, null)))
        }
    })
}

internal data class BrowserPracticeMode(
    val report: (InputAction, Boolean, Boolean) -> Unit,
    val onCommand: (ContextCommand) -> Unit
)

@Composable
internal fun ControllerPlaygroundScreen(input: AndroidInputAdapter, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val practice = remember(scope) {
        BrowserViewModel(
            readDirectory = { practiceDirectory(it) },
            discoverVolumes = { emptyList() },
            checkAccess = { SharedAccessStatus.PERMISSION_REQUIRED },
            hasSafAccess = { false },
            testScope = scope
        )
    }
    LaunchedEffect(practice) {
        practice.navigate(PanelId.FIRST, BrowserLocation.Private())
        practice.navigate(PanelId.SECOND, BrowserLocation.Private())
    }
    var checks by remember { mutableStateOf<Set<InputAction>>(emptySet()) }
    var groupChecked by remember { mutableStateOf(false) }
    var last by remember { mutableStateOf<Pair<InputAction, Boolean>?>(null) }
    fun exit() = input.show(InputMode.SETTINGS)

    Column(modifier.fillMaxSize()) {
        Row {
            Text(appText(Msg.pc_test_controls_11, checks.size), Modifier.weight(1f).padding(6.dp),
                style = MaterialTheme.typography.titleSmall)
            TextButton(onClick = ::exit) { Text(appText(Msg.pc_finish_test)) }
        }
        last?.let { (action, done) ->
            Text(
                appText(if (done) Msg.practice_done else Msg.practice_unchanged, stringResource(action.label)),
                Modifier.padding(horizontal = 8.dp),
                style = MaterialTheme.typography.bodySmall
            )
        }
        if (groupChecked) Text(appText(Msg.pc_group_selection_tested), Modifier.padding(horizontal = 8.dp),
            style = MaterialTheme.typography.bodySmall)
        FileManagerScreen(
            practice, Modifier.weight(1f), input, onExit = ::exit,
            practiceMode = BrowserPracticeMode(report = { action, performed, groupChanged ->
                last = action to performed
                if (performed) checks = checks + action
                if (groupChanged) groupChecked = true
            }, onCommand = { command ->
                val message = resources.getString(R.string.context_test_result, resources.getString(command.label))
                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            })
        )
    }
}
