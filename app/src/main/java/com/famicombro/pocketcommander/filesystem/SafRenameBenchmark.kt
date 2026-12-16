package com.famicombro.pocketcommander.filesystem

import android.content.ContentResolver
import android.net.Uri
import android.os.SystemClock
import android.provider.DocumentsContract as Documents
import android.provider.DocumentsContract.Document
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.IOException
import java.util.UUID

internal class SafRenameBenchmark(private val resolver: ContentResolver, private val tree: Uri) {
    private data class Entry(val uri: Uri, val name: String, val mime: String, val flags: Int)

    suspend fun run(
        stress: Boolean, observer: OperationObserver, publish: (String) -> Unit
    ) {
        val report = benchmarkHeader("volume=SAF mode=${if (stress) "stress" else "standard"}")
        try {
            if (tree.authority != "com.android.externalstorage.documents" || !Documents.isTreeUri(tree)) {
                report.appendLine("status=SKIPPED_PROVIDER_OUTSIDE_LOCAL_TEST_SCOPE")
                return
            }
            val parent = uri(Documents.getTreeDocumentId(tree))
            for (move in listOf(false, true)) {
                for (test in cases(stress)) {
                    if (move && test == "case_only") continue
                    currentCoroutineContext().ensureActive()
                    report.appendLine("[${if (move) "MOVE_DOCUMENT" else "RENAME_DOCUMENT"} $test]")
                    val rootName = "PocketCommander-Test-${UUID.randomUUID()}"
                    val root = create(parent, rootName, directory = true)
                    val known = hashSetOf(rootName)
                    try {
                        val rootEntry = info(root)
                        check(rootEntry.name == rootName && rootEntry.mime == Document.MIME_TYPE_DIR &&
                            children(root).isEmpty())
                        runCase(root, move, test, known, report, observer)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        report.appendLine("check_error=${error.javaClass.simpleName}")
                    } finally {
                        val start = SystemClock.elapsedRealtimeNanos()
                        val cleaned = runCatching { clean(root, known) }.getOrDefault(false)
                        report.appendLine("cleanup=${if (cleaned) "OK" else "INCOMPLETE"} cleanup_ns=${SystemClock.elapsedRealtimeNanos() - start}")
                    }
                    observer.fileProcessed()
                }
            }
            report.appendLine("status=FINISHED")
        } catch (_: CancellationException) {
            report.appendLine("status=CANCELLED")
        } catch (error: Exception) {
            report.appendLine("status=FAILED error=${error.javaClass.simpleName}")
        } finally {
            publish(report.toString())
        }
    }

    private suspend fun runCase(
        root: Uri, move: Boolean, test: String, known: MutableSet<String>, report: StringBuilder, observer: OperationObserver
    ) {
        val start = SystemClock.elapsedRealtimeNanos()
        fun build(parent: Uri, name: String, directory: Boolean = false, marker: Int = 42): Uri {
            known += name
            return create(parent, name, directory, marker)
        }
        val from = if (move) build(root, "from", true) else root
        val to = if (move) build(root, "to", true) else root
        val count = test.removePrefix("directory_").toIntOrNull()
        val directory = count != null || test == "directory_conflict"
        val oldName = when {
            test == "case_only" -> "sample.bin"
            directory -> "source"
            else -> "source.bin"
        }
        val newName = when {
            move -> oldName
            test == "case_only" -> "SAMPLE.bin"
            directory -> "target"
            else -> "target.bin"
        }
        val source = build(from, oldName, directory)
        repeat(count ?: 0) {
            currentCoroutineContext().ensureActive()
            build(source, "entry-$it.bin")
            if (it % 32 == 0) observer.fixtureProgress(it + 1, requireNotNull(count))
        }
        observer.fixtureProgress(0, 0)
        if (test == "file_conflict" || test == "directory_conflict") {
            val existing = build(to, newName, directory, 7)
            if (directory) build(existing, "incumbent.bin", marker = 7)
        }
        val item = info(source)
        val flag = if (move) Document.FLAG_SUPPORTS_MOVE else Document.FLAG_SUPPORTS_RENAME
        val before = children(to).firstOrNull { it.name == newName }
        if (test == "concurrent_create") coroutineScope {
            known += newName
            async(Dispatchers.IO) { create(to, newName, directory = false, marker = 7) }.await()
        }
        val incumbent = children(to).firstOrNull { it.name == newName }
        val declared = item.flags and flag != 0
        report.appendLine("flag_declared=$declared target_before=${before != null} target_at_call=${incumbent != null} " +
            "prepare_ns=${SystemClock.elapsedRealtimeNanos() - start}")
        currentCoroutineContext().ensureActive()
        val began = SystemClock.elapsedRealtimeNanos()
        val result = runCatching {
            if (move) Documents.moveDocument(resolver, source, from, to)
            else Documents.renameDocument(resolver, source, newName)
        }
        val duration = SystemClock.elapsedRealtimeNanos() - began
        val returned = result.getOrNull()
        report.appendLine("result=${result.exceptionOrNull()?.javaClass?.simpleName ?: if (returned == null) "NULL" else "RETURNED_URI"} call_ns=$duration")
        val outputEntries = children(to)
        val finalTarget = outputEntries.firstOrNull { it.name == newName }
        val output = returned?.let { value -> outputEntries.firstOrNull { it.uri == value } }
        if (output != null) known += output.name
        val original = children(from).firstOrNull { it.name == oldName }
        var incumbentPreserved: Boolean? = null
        if (incumbent != null && incumbent.uri != source) {
            incumbentPreserved = if (finalTarget?.uri != incumbent.uri) false
                else if (directory) children(finalTarget.uri).any { it.name == "incumbent.bin" && marker(it.uri) == 7 }
                else marker(finalTarget.uri) == 7
        }
        report.appendLine("source_present=${original != null} source_payload_preserved=${if (original != null && !directory) marker(original.uri) == 42 else "-"} " +
            "target_present=${finalTarget != null} returned_requested_name=${output?.name == newName} " +
            "returned_other_name=${output != null && output.name != newName} incumbent_preserved=${incumbentPreserved ?: "-"}")
        if (count != null && output != null) report.appendLine("children=${children(output.uri).size}/$count")
    }

    private fun uri(id: String): Uri = Documents.buildDocumentUriUsingTree(tree, id)

    private fun create(parent: Uri, name: String, directory: Boolean, marker: Int = 42): Uri {
        val result = Documents.createDocument(resolver, parent,
            if (directory) Document.MIME_TYPE_DIR else "application/octet-stream", name)
            ?: throw IOException()
        if (!directory) resolver.openOutputStream(result, "w")?.use { it.write(marker) } ?: throw IOException()
        return result
    }

    private fun info(document: Uri): Entry = resolver.query(document, columns, null, null, null)?.use {
        if (!it.moveToFirst()) throw IOException()
        Entry(document, it.getString(1), it.getString(2), it.getInt(3))
    } ?: throw IOException()

    private fun children(parent: Uri): List<Entry> {
        val childUri = Documents.buildChildDocumentsUriUsingTree(tree, Documents.getDocumentId(parent))
        return resolver.query(childUri, columns, null, null, null)?.use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(Entry(uri(cursor.getString(0)), cursor.getString(1), cursor.getString(2), cursor.getInt(3)))
                }
            }
        } ?: throw IOException()
    }

    private fun marker(document: Uri): Int? = resolver.openInputStream(document)?.use { it.read() }

    private fun clean(root: Uri, known: Set<String>): Boolean {
        fun remove(entry: Entry, depth: Int): Boolean {
            if (depth > 4 || entry.name !in known) return false
            if (entry.mime == Document.MIME_TYPE_DIR) {
                val complete = children(entry.uri).map { remove(it, depth + 1) }.all { it }
                if (!complete || children(entry.uri).isNotEmpty()) return false
            }
            return Documents.deleteDocument(resolver, entry.uri)
        }
        return remove(info(root), 0)
    }

    companion object {
        private val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE, Document.COLUMN_FLAGS)
        private fun cases(stress: Boolean): List<String> = if (stress) listOf("directory_10000") else listOf(
            "file", "directory_0", "directory_10", "directory_1000", "file_conflict", "directory_conflict",
            "case_only", "concurrent_create")
        fun size(stress: Boolean): Long = (cases(stress).size * 2 - if (stress) 0 else 1).toLong()
    }
}
