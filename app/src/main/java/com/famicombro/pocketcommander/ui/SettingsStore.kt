package com.famicombro.pocketcommander.ui

import android.content.Context
import com.famicombro.pocketcommander.BuildConfig
import com.famicombro.pocketcommander.input.*
import com.famicombro.pocketcommander.ui.theme.*
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardOpenOption.CREATE_NEW

internal class RollbackFailure(cause: Throwable) : Exception(cause)

// Prepare the whole theme set before touching any live preference or palette.
internal fun replaceSettings(
    parent: File, next: SettingsSnapshot, old: Map<String, BackupFields>,
    write: (String, BackupFields) -> Unit
) {
    val live = parent.resolve("themes").toPath()
    val stage = Files.createTempDirectory(parent.toPath(), "settings-")
    val previous = stage.resolve("previous")
    val prepared = stage.resolve("next")
    var installed = false
    val changed = mutableListOf<String>()
    var keep = false
    try {
        Files.createDirectory(prepared)
        for (theme in next.themes) {
            val file = prepared.resolve(theme.id)
            require(file.parent == prepared && file.fileName.toString() == theme.id)
            Files.write(file, ThemeFile.encode(theme.palette).toByteArray(), CREATE_NEW)
            check(ThemeFile.encode(Files.newInputStream(file).use(ThemeFile::read)) == ThemeFile.encode(theme.palette))
        }
        if (Files.exists(live)) Files.move(live, previous, ATOMIC_MOVE)
        Files.move(prepared, live, ATOMIC_MOVE)
        installed = true
        for ((key, group) in next.groups) {
            changed.add(key) // Even a failed SharedPreferences commit can change the memory copy.
            write(key, group)
        }
    } catch (failure: Exception) {
        for (key in changed.asReversed()) {
            try { write(key, old.getValue(key)) } catch (_: Exception) { keep = true }
        }
        try {
            if (installed) Files.move(live, prepared, ATOMIC_MOVE)
            if (Files.exists(previous)) Files.move(previous, live, ATOMIC_MOVE)
        } catch (_: Exception) { keep = true }
        if (keep) throw RollbackFailure(failure)
        throw failure
    } finally {
        if (!keep) runCatching { stage.toFile().deleteRecursively() }
    }
}

internal class SettingsStore(private val context: Context) {
    private fun prefs(group: String) = context.getSharedPreferences(group, Context.MODE_PRIVATE)

    private fun snapshot() = SettingsDocument.keys.mapValues { (group, allowed) ->
        prefs(group).all.filterKeys { it in allowed }
    }

    fun export(themes: List<SavedTheme>): ByteArray {
        val fields = snapshot().toMutableMap()
        val layout = InputBindingStore(context).load()
        fields["controller_bindings"] = mapOf("layout" to InputBindingStore.encode(layout))
        val bytes = SettingsDocument.encode(SettingsSnapshot(fields, themes), BuildConfig.VERSION_NAME)
        SettingsDocument.read(bytes.inputStream())
        return bytes
    }

    fun restore(next: SettingsSnapshot, devices: List<ConnectedController>) {
        val rawLayout = next.groups.getValue("controller_bindings")["layout"] as? String
        val layout = InputBindingStore.decode(rawLayout)
        if (rawLayout != null) {
            val roundTrip = InputBindingStore.encode(layout)
            require(ThemeJson(roundTrip, true).read() == ThemeJson(rawLayout, true).read())
        }
        for (device in devices) require(layout.missingRequired(device.profile, device.keyboard).isEmpty())
        val old = snapshot()
        replaceSettings(context.noBackupFilesDir, next, old) { group, data ->
            if (group == "controller_bindings" && data === next.groups[group]) {
                check(InputBindingStore(context).saveConfirmed(layout))
            } else {
                val editor = prefs(group).edit()
                SettingsDocument.keys.getValue(group).forEach { editor.remove(it) }
                for ((key, value) in data) when (value) {
                    is Int -> editor.putInt(key, value)
                    is String -> editor.putString(key, value)
                    is Boolean -> editor.putBoolean(key, value)
                    else -> error("Invalid preference type")
                }
                check(editor.commit())
            }
        }
    }
}
