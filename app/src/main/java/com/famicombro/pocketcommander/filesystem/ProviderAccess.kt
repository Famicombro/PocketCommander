package com.famicombro.pocketcommander.filesystem

import com.famicombro.pocketcommander.R.string as Msg
import com.famicombro.pocketcommander.appText

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Process
import android.provider.DocumentsContract.Document
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.CancellationException

internal enum class ProviderKind { DIRECT, SAF, SHIZUKU, ROOT }
internal enum class Ability { LIST, READ, WRITE, CREATE_DIRECTORY, RENAME, DELETE, SAFE_REPLACE }
internal enum class Grant { NONE, READ_ONLY, READ_WRITE }

/** Snapshot for presentation and preflight only. Mutations check the live node again. */
internal data class ProviderAccess(
    val provider: ProviderKind,
    val supported: Set<Ability>,
    val grant: Grant,
    val permitted: Set<Ability> = supported
) {
    fun allows(action: Ability): Boolean = action in supported && action in permitted &&
        (grant == Grant.READ_WRITE || grant == Grant.READ_ONLY && (action == Ability.READ || action == Ability.LIST))
}

internal fun safAccess(directory: Boolean, flags: Int, root: Boolean, grant: Grant): ProviderAccess {
    val supported = buildSet {
        add(if (directory) Ability.LIST else Ability.READ)
        if (directory && flags and Document.FLAG_DIR_SUPPORTS_CREATE != 0) {
            add(Ability.CREATE_DIRECTORY)
            add(Ability.WRITE)
        }
        if (!directory && flags and Document.FLAG_SUPPORTS_WRITE != 0) add(Ability.WRITE)
        if (!root && flags and Document.FLAG_SUPPORTS_DELETE != 0) add(Ability.DELETE)
        if (!root && flags and Document.FLAG_SUPPORTS_RENAME != 0) add(Ability.RENAME)
    }
    return ProviderAccess(ProviderKind.SAF, supported, grant)
}

internal const val TREE_READ = Intent.FLAG_GRANT_READ_URI_PERMISSION
internal const val TREE_WRITE = Intent.FLAG_GRANT_WRITE_URI_PERMISSION
internal const val TREE_MODES = TREE_READ or TREE_WRITE

internal fun treeGrant(modes: Int): Grant = when (modes and TREE_MODES) {
    TREE_MODES -> Grant.READ_WRITE
    TREE_READ -> Grant.READ_ONLY
    else -> Grant.NONE
}

internal fun Context.liveTreeModes(tree: Uri): Int {
    fun mode(flag: Int) = if (checkUriPermission(tree, Process.myPid(), Process.myUid(), flag) ==
        PackageManager.PERMISSION_GRANTED) flag else 0
    return mode(TREE_READ) or mode(TREE_WRITE)
}

internal fun persistTreeModes(result: Int, live: Int, persisted: Int, take: (Int) -> Unit) {
    if (result and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION == 0) return
    val wanted = result and live and TREE_MODES
    if (treeGrant(live) == Grant.NONE) return
    val missing = wanted and persisted.inv()
    if (missing == 0) return
    fun attempt(flags: Int): Boolean = try {
        take(flags)
        true
    } catch (e: CancellationException) {
        throw e
    } catch (_: SecurityException) {
        false
    } catch (_: IllegalArgumentException) {
        false
    } catch (_: UnsupportedOperationException) {
        false
    }
    if (!attempt(missing) && missing == TREE_MODES) attempt(TREE_READ)
}

internal fun Context.persistTreeGrant(tree: Uri, result: Int) {
    val saved = contentResolver.persistedUriPermissions.firstOrNull { it.uri == tree }
    val persisted = (if (saved?.isReadPermission == true) TREE_READ else 0) or
        (if (saved?.isWritePermission == true) TREE_WRITE else 0)
    persistTreeModes(result, liveTreeModes(tree), persisted) {
        contentResolver.takePersistableUriPermission(tree, it)
    }
}

internal fun interface SafeReplacement {
    suspend fun commit(prepared: OperationNode): OperationNode
}

internal data class ExternalAddress(val volume: String, val parts: List<String>) {
    fun containsChild(other: ExternalAddress?): Boolean =
        other != null && volume == other.volume && other.parts.size > parts.size &&
            other.parts.take(parts.size) == parts
}

// Comparing addresses is not permission to open a document as a filesystem path.
// Named roots (e.g. "home") can alias a folder on another root.
private val volumePattern = Regex("primary|[0-9a-f]{4}-[0-9a-f]{4}|[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}")

internal fun externalDocumentAddress(authority: String?, id: String): ExternalAddress? {
    if (authority != "com.android.externalstorage.documents" || ':' !in id) return null
    val volume = id.substringBefore(':').lowercase()
    if (!volumePattern.matches(volume)) return null
    val parts = id.substringAfter(':').let { if (it.isEmpty()) emptyList() else it.split('/') }
    if (parts.any { it.isEmpty() || it == "." || it == ".." || '\\' in it }) return null
    return ExternalAddress(volume, parts.map(String::lowercase))
}

internal fun privilegedAddress(mode: ReadMode, parts: List<String>): ObjectAddress {
    val names = parts.map(String::lowercase)
    if (mode == ReadMode.ADB) return ObjectAddress(protectedAdb = true,
        external = ExternalAddress("primary", listOf("android") + names))
    val external = when {
        names.take(3) == listOf("storage", "emulated", "0") ||
            names.take(3) == listOf("data", "media", "0") -> ExternalAddress("primary", names.drop(3))
        names.size >= 2 && names.first() == "storage" && volumePattern.matches(names[1]) ->
            ExternalAddress(names[1], names.drop(2))
        else -> null
    }
    // Unknown mount aliases must never become evidence of separation. Reject copying
    // an ancestor of shared storage or a raw mount tree into the volume it may contain.
    val separate = when (names.firstOrNull()) {
        "data" -> names.size > 1 && names[1] !in setOf("media", "mirror", "mnt", "media_mirror")
        "system", "vendor", "product", "system_ext", "odm", "apex", "cache", "metadata" -> true
        else -> false
    }
    return ObjectAddress(rootSource = true, outsideShared = separate, external = external)
}

internal data class ObjectAddress(
    val rootSource: Boolean = false,
    val outsideShared: Boolean = false,
    val protectedAdb: Boolean = false,
    val appPrivate: Boolean = false,
    val isolatedArchiveSource: Boolean = false,
    val local: Path? = null,
    val external: ExternalAddress? = null,
    val document: Pair<String?, String>? = null,
    val tree: String? = null
) {
    fun relation(other: ObjectAddress): Relation {
        if (appPrivate && other.external != null && (other.protectedAdb || other.rootSource)) return Relation.DISTINCT
        if (rootSource && outsideShared && other.external != null) return Relation.DISTINCT
        if (rootSource && external != null && other.appPrivate) return Relation.DISTINCT
        if (protectedAdb && other.appPrivate) return Relation.DISTINCT
        if (document != null && document == other.document) return Relation.SAME
        if (local != null && other.local != null) {
            if (local == other.local || Files.isSameFile(local, other.local)) return Relation.SAME
            if (other.local.startsWith(local) || external?.containsChild(other.external) == true)
                return Relation.DESCENDANT
            return Relation.DISTINCT
        }
        if (isolatedArchiveSource && !other.isolatedArchiveSource) return Relation.DISTINCT
        if (external != null && other.external != null) {
            if (external == other.external) return Relation.SAME
            if (external.containsChild(other.external)) return Relation.DESCENDANT
            return Relation.DISTINCT
        }
        if (tree != null && tree == other.tree && document != null && other.document != null &&
            document.first != null && document.first == other.document.first)
            return Relation.DISTINCT
        return Relation.UNKNOWN
    }
}

internal enum class Relation { SAME, DESCENDANT, DISTINCT, UNKNOWN }

internal fun OperationNode.requireSeparate(other: OperationNode) {
    if (address.relation(other.address) != Relation.DISTINCT)
        throw IOException(appText(Msg.pc_source_and_destination_may_overlap))
}
