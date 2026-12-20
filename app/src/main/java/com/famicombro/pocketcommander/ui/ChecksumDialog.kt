package com.famicombro.pocketcommander.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.SystemClock
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.famicombro.pocketcommander.R
import com.famicombro.pocketcommander.appText
import com.famicombro.pocketcommander.filesystem.FileChecksums
import com.famicombro.pocketcommander.filesystem.OperationNode
import com.famicombro.pocketcommander.filesystem.OperationSource
import com.famicombro.pocketcommander.filesystem.OperationStorage
import com.famicombro.pocketcommander.filesystem.computeChecksums
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runInterruptible
import java.io.EOFException

internal data class ChecksumProgress(val preparing: Boolean, val bytes: Long, val total: Long?)

internal class ChecksumDialog(val parent: FileOperationDialog.Message) : FileOperationDialog {
    var job: Job? = null
    var result by mutableStateOf<FileChecksums?>(null)
    var failure by mutableStateOf<String?>(null)
    val busy get() = result == null && failure == null
    val progress = MutableStateFlow(ChecksumProgress(false, 0, null))
    var cursor by mutableStateOf(0)
    val lastIndex get() = if (result == null) 0 else 5

    fun move(delta: Int) {
        cursor = Math.floorMod(cursor + delta, lastIndex + 1)
    }

    fun copy(context: Context, index: Int) {
        val sums = result ?: return
        val values = listOf(sums.crc32, sums.md5, sums.sha1, sums.sha256)
        val labels = context.resources.getStringArray(R.array.checksum_names)
        val text = values.getOrNull(index) ?: values.indices.joinToString("\n") { "${labels[it]}: ${values[it]}" }
        val label = labels.getOrNull(index) ?: appText(R.string.checksums)
        try {
            val clipboard = checkNotNull(context.getSystemService(ClipboardManager::class.java))
            clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
            if (android.os.Build.VERSION.SDK_INT < 33) {
                Toast.makeText(context, R.string.checksum_copied, Toast.LENGTH_SHORT).show()
            }
        } catch (_: RuntimeException) {
            Toast.makeText(context, R.string.checksum_copy_failed, Toast.LENGTH_SHORT).show()
        }
    }

    suspend fun read(storage: OperationStorage, source: OperationSource): FileChecksums {
        val context = currentCoroutineContext()
        var lastUpdate = 0L
        fun report(preparing: Boolean, bytes: Long, total: Long?) {
            context.ensureActive()
            val now = SystemClock.elapsedRealtime()
            if (bytes == 0L || now - lastUpdate >= 100L) {
                progress.value = ChecksumProgress(preparing, bytes, total)
                lastUpdate = now
            }
        }
        suspend fun digest(node: OperationNode): FileChecksums {
            val total = node.size?.takeIf { it >= 0L }
            if (node.isDirectory || (source.item.size != null && total != source.item.size)) throw EOFException()
            return runInterruptible {
                node.openRead().use { stream ->
                    computeChecksums(stream, total) { bytes -> report(false, bytes, total) }
                }
            }
        }

        val archive = (source.parent as? BrowserLocation.Archive)?.source
        val sums = if (archive == null) {
            digest(storage.source(source))
        } else {
            var staged = 0L
            report(true, 0, archive.item.size)
            storage.withArchive(archive, onBytes = { count ->
                staged += count
                report(true, staged, archive.item.size)
            }) { root, node ->
                val entry = root.at(source.item.resource.id.split('/'))
                digest(node(entry, source.item.name))
            }
        }
        context.ensureActive()
        // Check the original listing again without reopening the data stream.
        storage.source(archive ?: source)
        return sums
    }
}
