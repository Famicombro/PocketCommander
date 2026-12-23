package com.famicombro.pocketcommander.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import com.famicombro.pocketcommander.R.string as Msg
import com.famicombro.pocketcommander.filesystem.PublicationPrompts
import com.famicombro.pocketcommander.input.AndroidInputAdapter
import com.famicombro.pocketcommander.filesystem.PublicationPrompts.Kind
import kotlinx.coroutines.*

@Composable
internal fun PublicationDialogs(input: AndroidInputAdapter) {
    val journal = PublicationPrompts.journal ?: return
    LaunchedEffect(journal) {
        delay(1500)
        withContext(Dispatchers.IO) {
            val rows = try { journal.recoverable() } catch (_: Exception) { return@withContext }
            if (rows.verified.isNotEmpty() && PublicationPrompts.ask(Kind.DELETE_TEMP, rows.verified.size)) {
                val removed = runCatching { journal.cleanup(rows.verified) }.getOrDefault(0)
                if (removed != rows.verified.size) PublicationPrompts.ask(Kind.CLEANUP_FAILED)
            }
            if (rows.uncertain.isNotEmpty() && PublicationPrompts.ask(Kind.FORGET_RECORDS, rows.uncertain.size)) {
                runCatching { journal.forget(rows.uncertain) }
            }
        }
    }
    val request by PublicationPrompts.pending.collectAsState()
    request?.let { prompt ->
        key(prompt) {
            val cleanup = prompt.kind != Kind.MOVE
            ControllerConfirmationDialog(input,
                stringResource(if (cleanup) Msg.pc_temp_cleanup else Msg.pc_compatibility_title),
                stringResource(if (prompt.kind == Kind.DELETE_TEMP) Msg.pc_delete else Msg.pc_continue),
                stringResource(Msg.pc_cancel), { prompt.answer.complete(true) }, { prompt.answer.complete(false) }) {
                Text(when (prompt.kind) {
                    Kind.CLEANUP_FAILED -> stringResource(Msg.pc_temp_cleanup_failed)
                    Kind.FORGET_RECORDS -> stringResource(Msg.pc_temp_unconfirmed, prompt.count)
                    Kind.DELETE_TEMP -> stringResource(Msg.pc_temp_cleanup_detail, prompt.count)
                    Kind.MOVE -> stringResource(Msg.pc_compatibility_move)
                })
            }
        }
    }
}
