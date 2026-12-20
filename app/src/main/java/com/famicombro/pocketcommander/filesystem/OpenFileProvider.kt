package com.famicombro.pocketcommander.filesystem

import com.famicombro.pocketcommander.R.string as Msg
import com.famicombro.pocketcommander.appText

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.OpenableColumns
import java.io.FileNotFoundException
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal data class OpenTarget(val uri: Uri, val mime: String) {
    fun viewIntent(): Intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
}

class OpenFileProvider : ContentProvider() {
    private data class Grant(
        val name: String,
        val local: LocalOperationNode?,
        val size: Long?,
        val mime: String,
        var expires: Long,
        val snapshot: ExternalSnapshot?
    )

    private class ExternalSnapshot(val descriptor: ParcelFileDescriptor, private val stage: OperationCache.Stage) {
        fun close() {
            try { descriptor.close() } finally { stage.close() }
        }
    }

    companion object {
        private const val GRANT_MILLIS = 60 * 60 * 1000L
        private val grants = LinkedHashMap<String, Grant>()
        private val cacheScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        private fun discardExpiredGrants() {
            val now = SystemClock.elapsedRealtime()
            val expired = synchronized(grants) {
                val removed = mutableListOf<ExternalSnapshot>()
                grants.values.removeAll { grant ->
                    if (grant.expires > now) false else {
                        grant.snapshot?.let(removed::add)
                        true
                    }
                }
                removed
            }
            var firstFailure: Throwable? = null
            var failures = 0
            expired.forEach { snapshot ->
                runCatching { snapshot.close() }.onFailure {
                    if (firstFailure == null) firstFailure = it
                    failures++
                }
            }
            firstFailure?.let { logOperationFailure(FailureEvent.SNAPSHOT_RELEASE, it, failures) }
        }

        internal fun register(context: Context, node: OperationNode, mime: String): Uri {
            val batch = Batch(context)
            val uri = batch.prepare(node, mime) {}
            batch.publish()
            return uri
        }
    }

    // Keep ZIP handles out of grants. Only the verified anonymous copy survives extraction.
    internal class Batch(private val context: Context, private val onBytes: (Long) -> Unit = {}) {
        private val pending = linkedMapOf<String, Grant>()

        fun prepare(node: OperationNode, mime: String, check: () -> Unit): Uri {
            require(!node.isDirectory && (node is LocalOperationNode || node is AdbNode || node.hasImmutableZipSnapshot()))
            val token = UUID.randomUUID().toString()
            val size = node.size
            val snapshot = if (node !is LocalOperationNode) {
                val stage = OperationCache.get(context.cacheDir).create(size, anonymous = true)
                try {
                    val descriptor = verifiedSnapshot(stage.directory, node, check, onBytes).use { ParcelFileDescriptor.dup(it.fd) }
                    ExternalSnapshot(descriptor, stage)
                } catch (error: Throwable) {
                    stage.close()
                    throw error
                }
            } else null
            pending[token] = Grant(node.name, node as? LocalOperationNode, size, mime, 0, snapshot)
            return Uri.Builder().scheme("content").authority("${context.packageName}.open")
                .appendPath(token).build()
        }

        // Start one lifetime for the whole selection only after all streams are ready.
        fun publish() {
            if (pending.isEmpty()) return
            discardExpiredGrants()
            val expiry = SystemClock.elapsedRealtime() + GRANT_MILLIS
            pending.values.forEach { it.expires = expiry }
            synchronized(grants) { grants.putAll(pending) }
            cacheScope.launch {
                delay(GRANT_MILLIS)
                discardExpiredGrants()
            }
        }

        fun discard() {
            for ((token, grant) in pending) {
                if (grant.expires == 0L || synchronized(grants) { grants.remove(token) === grant }) {
                    runCatching { grant.snapshot?.close() }
                        .onFailure { logOperationFailure(FailureEvent.SNAPSHOT_RELEASE, it) }
                }
            }
            pending.clear()
        }
    }

    override fun onCreate(): Boolean {
        // A recipient can contact this provider before MainActivity is created.
        context?.let { app ->
            com.famicombro.pocketcommander.AppLanguageSettings.initialize(app)
            cacheScope.launch {
                runCatching { OperationCache.get(app.cacheDir).trim() }
                    .onFailure { logOperationFailure(FailureEvent.CACHE_TRIM, it) }
            }
        }
        return true
    }

    private fun grant(uri: Uri): Grant {
        val token = uri.pathSegments.singleOrNull()
        return synchronized(grants) { grants[token] }?.takeIf { it.expires > SystemClock.elapsedRealtime() }
            ?: throw FileNotFoundException(appText(Msg.grant_unavailable))
    }

    override fun getType(uri: Uri): String? =
        try { grant(uri).mime } catch (_: FileNotFoundException) { null }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        val file = grant(uri)
        val columns = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(columns).apply {
            addRow(columns.map {
                when (it) {
                    OpenableColumns.DISPLAY_NAME -> file.name
                    OpenableColumns.SIZE -> file.size
                    else -> null
                }
            })
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException(appText(Msg.grant_read_only))
        return try {
            val grant = grant(uri)
            grant.local?.openReadDescriptor() ?: synchronized(grants) {
                if (grants[uri.lastPathSegment] !== grant) throw FileNotFoundException()
                val fd = requireNotNull(grant.snapshot).descriptor
                ParcelFileDescriptor.open(java.io.File("/proc/self/fd/${fd.fd}"), ParcelFileDescriptor.MODE_READ_ONLY)
            }
        } catch (error: Exception) {
            throw FileNotFoundException(appText(Msg.selected_file_missing)).apply { initCause(error) }
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()
}
