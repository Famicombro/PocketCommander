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
        val node: OperationNode,
        val size: Long?,
        val mime: String,
        val expires: Long,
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
            require(node is LocalOperationNode || node is AdbNode)
            discardExpiredGrants()
            val token = UUID.randomUUID().toString()
            val size = node.size
            val snapshot = if (node is AdbNode) {
                val stage = OperationCache.get(context.cacheDir).create(size, anonymous = true)
                try {
                    val descriptor = verifiedSnapshot(stage.directory, node).use { ParcelFileDescriptor.dup(it.fd) }
                    ExternalSnapshot(descriptor, stage)
                } catch (error: Throwable) {
                    stage.close()
                    throw error
                }
            } else null
            val grant = Grant(node, size, mime, SystemClock.elapsedRealtime() + GRANT_MILLIS, snapshot)
            synchronized(grants) { grants[token] = grant }
            cacheScope.launch {
                delay(GRANT_MILLIS)
                val expired = synchronized(grants) { grants.remove(token) }
                runCatching { expired?.snapshot?.close() }
                    .onFailure { logOperationFailure(FailureEvent.SNAPSHOT_RELEASE, it) }
            }
            return Uri.Builder().scheme("content").authority("${context.packageName}.open")
                .appendPath(token).build()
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
                    OpenableColumns.DISPLAY_NAME -> file.node.name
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
            when (val node = grant.node) {
                is LocalOperationNode -> node.openReadDescriptor()
                is AdbNode -> synchronized(grants) {
                    if (grants[uri.lastPathSegment] !== grant) throw FileNotFoundException()
                    val fd = requireNotNull(grant.snapshot).descriptor
                    ParcelFileDescriptor.open(java.io.File("/proc/self/fd/${fd.fd}"), ParcelFileDescriptor.MODE_READ_ONLY)
                }
                else -> throw FileNotFoundException()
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
