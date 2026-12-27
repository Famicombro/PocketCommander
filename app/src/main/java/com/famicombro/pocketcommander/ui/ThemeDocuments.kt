package com.famicombro.pocketcommander.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.famicombro.pocketcommander.filesystem.*
import com.famicombro.pocketcommander.model.FileItem
import com.famicombro.pocketcommander.ui.theme.*
import java.nio.file.Files
import java.nio.file.StandardOpenOption.CREATE_NEW
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal const val SETTINGS_SUFFIX = ".pcsettings"
private const val THEME_SUFFIX = ".pctheme"

internal fun FileItem.isThemeDocument() = !isDirectory && name.endsWith(THEME_SUFFIX, ignoreCase = true)

internal fun themeExportName(input: String): String = documentName(input, THEME_SUFFIX)

internal fun documentName(input: String, suffix: String): String {
    val name = input.trim()
    val base = if (name.endsWith(suffix, ignoreCase = true)) name.dropLast(suffix.length) else name
    validateOperationName(base)
    return if (base == name) name + suffix else name
}

internal enum class SettingsPath { IMPORT, EXPORT }
internal class ThemePicker(val export: ImportedTheme? = null, val settings: SettingsPath? = null) {
    val importing = export == null && settings != SettingsPath.EXPORT
    fun accepts(item: FileItem) = importing && !item.isDirectory &&
        if (settings == SettingsPath.IMPORT) item.name.endsWith(SETTINGS_SUFFIX, true) else item.isThemeDocument()
}

@Composable
internal fun currentThemeForExport(): ImportedTheme {
    val mode = LocalThemeMode.current
    val current = LocalImportedTheme.current
    return current ?: ImportedTheme(stringResource(mode.title), mode.isDark(isSystemInDarkTheme()),
        MaterialTheme.colorScheme, pocketColors)
}

internal suspend fun readThemeDocument(node: OperationNode): ImportedTheme = withContext(Dispatchers.IO) {
    require(!node.isDirectory && node.name.endsWith(THEME_SUFFIX, ignoreCase = true))
    node.openRead().use(ThemeFile::read)
}

// Use the same isolated staging and verified copy path as generated archives.
internal suspend fun exportThemeDocument(
    theme: ImportedTheme, name: String, destination: OperationNode, cache: OperationCache,
    conflict: suspend (TransferConflict) -> ConflictChoice
): Boolean = withContext(Dispatchers.IO) {
    val filename = themeExportName(name)
    exportDocument(ThemeFile.encode(theme).toByteArray(), filename, destination, cache, conflict)
}

internal suspend fun exportDocument(
    bytes: ByteArray, filename: String, destination: OperationNode, cache: OperationCache,
    conflict: suspend (TransferConflict) -> ConflictChoice
): Boolean {
    return cache.create(bytes.size.toLong()).use { stage ->
        val root = stage.directory.toPath().toRealPath()
        val path = Files.write(root.resolve(filename), bytes, CREATE_NEW)
        val source = LocalOperationNode(root, path, stagedArchive = true)
        var completed = false
        FileOperations().copy(source, destination, onCompleted = { completed = true }, onConflict = conflict)
        completed
    }
}
