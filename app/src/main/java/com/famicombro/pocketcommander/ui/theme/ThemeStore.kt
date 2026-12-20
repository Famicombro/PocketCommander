package com.famicombro.pocketcommander.ui.theme

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class SavedTheme(val id: String, val palette: ImportedTheme)

// Private copies only. Never use a document's name or URI to derive a path.
internal class ThemeStore(private val directory: () -> File) {
    private val idPattern = Regex("[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}")

    suspend fun load(): List<SavedTheme> {
        val root = directory()
        if (!Files.isDirectory(root.toPath(), NOFOLLOW_LINKS)) return emptyList()
        return buildList {
            for (file in root.listFiles().orEmpty()) {
                currentCoroutineContext().ensureActive()
                if (!idPattern.matches(file.name) || !Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS)) continue
                try {
                    val palette = Files.newInputStream(file.toPath(), NOFOLLOW_LINKS).use(ThemeFile::read)
                    add(SavedTheme(file.name, palette))
                } catch (_: java.io.IOException) {
                    // A broken private copy cannot prevent loading other themes.
                } catch (_: IllegalArgumentException) {
                    // Unsupported or malformed copy.
                }
            }
        }.sortedBy { it.palette.name }
    }

    fun save(theme: ImportedTheme): SavedTheme {
        val root = directory().toPath()
        Files.createDirectories(root)
        check(Files.isDirectory(root, NOFOLLOW_LINKS))
        val id = UUID.randomUUID().toString()
        val tmp = Files.createTempFile(root, "import-", ".tmp")
        try {
            Files.write(tmp, ThemeFile.encode(theme).toByteArray())
            Files.move(tmp, root.resolve(id))
        } finally {
            Files.deleteIfExists(tmp)
        }
        return SavedTheme(id, theme)
    }

    fun remove(id: String) {
        require(idPattern.matches(id))
        val root = directory().toPath()
        check(Files.isDirectory(root, NOFOLLOW_LINKS))
        Files.delete(root.resolve(id))
    }
}
