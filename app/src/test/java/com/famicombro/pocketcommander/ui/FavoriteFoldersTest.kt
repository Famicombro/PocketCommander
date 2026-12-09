package com.famicombro.pocketcommander.ui

import com.famicombro.pocketcommander.filesystem.SharedVolume
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class FavoriteFoldersTest {
    private val downloads = FavoriteTarget.Shared("primary", listOf("Download"))
    private val games = FavoriteTarget.Saf("content://provider/tree/root", "root",
        listOf(SafFolder("opaque#42", "Игры")))
    private val privateFolder = FavoriteTarget.Private(listOf("test"))

    @Test
    fun storesNamesOrderAndEveryTargetAcrossReloads() {
        var encoded = ""
        val store = FavoriteFolders(encoded) { encoded = it }
        assertTrue(store.add(FavoriteFolder("Игры\tи\nсохранения", games)))
        assertTrue(store.add(FavoriteFolder("Загрузки", downloads)))
        assertTrue(store.add(FavoriteFolder("Приватная", privateFolder)))
        assertTrue(store.move(privateFolder, -1))
        assertTrue(store.rename(downloads, "Загрузки Québec"))
        val restored = FavoriteFolders(encoded) { encoded = it }
        assertEquals(store.entries.value, restored.entries.value)
        assertEquals(listOf(games, privateFolder, downloads), restored.entries.value.map { it.target })
        assertTrue(restored.remove(games))
        assertFalse(restored.remove(games))
        assertEquals(listOf(privateFolder, downloads), restored.entries.value.map { it.target })
        assertFalse(restored.move(privateFolder, -1))
        assertFalse(restored.move(downloads, 1))
        assertFalse(restored.rename(downloads, " "))
        assertTrue(restored.move(privateFolder, 1))
        assertEquals(listOf(downloads, privateFolder), FavoriteFolders(encoded) {}.entries.value.map { it.target })
    }

    @Test
    fun duplicateTargetsDoNotChangeNameOrOrder() {
        val store = FavoriteFolders("") {}
        assertTrue(store.add(FavoriteFolder("Original", downloads)))
        assertFalse(store.add(FavoriteFolder("Alias", downloads)))
        val systemSaf = FavoriteTarget.Saf("content://com.android.externalstorage.documents/tree/primary%3ADownload",
            "primary:Download", emptyList())
        assertFalse(store.add(FavoriteFolder("SAF alias", systemSaf)))
        assertTrue(store.add(FavoriteFolder("Games", games)))
        val sameDocument = FavoriteTarget.Saf("content://provider/tree/opaque%2342", "opaque#42", emptyList())
        assertFalse(store.add(FavoriteFolder("Alias", sameDocument)))
        assertTrue(store.add(FavoriteFolder("Different provider", sameDocument.copy(tree = "content://other/tree/opaque%2342"))))
        assertEquals(listOf("Original", "Games", "Different provider"), store.entries.value.map { it.name })
    }

    @Test
    fun removableVolumeUsesItsUuidEvenWhenMountPathChanges() {
        val original = SharedVolume(File("first"), "SD", false, false, "9ABC-1234")
        val target = FavoriteTarget.from(BrowserLocation.Shared(original, listOf("Games")))!!
        assertNull(target.location(emptyList()))
        assertNull(target.location(listOf(original.copy(uuid = "0000-0000"))))
        val remounted = original.copy(root = File("second"), uuid = "9abc-1234")
        assertEquals(BrowserLocation.Shared(remounted, listOf("Games")), target.location(listOf(remounted)))
        assertNull(FavoriteTarget.from(BrowserLocation.Shared(original.copy(uuid = null))))
    }

    @Test
    fun removingSeveralBookmarksPreservesTheOtherEntriesOnReload() {
        var saved = ""
        val store = FavoriteFolders("") { saved = it }
        listOf(downloads, games, privateFolder).forEach { store.add(FavoriteFolder("Folder", it)) }
        assertTrue(store.remove(setOf(downloads, privateFolder)))
        assertEquals(listOf(games), FavoriteFolders(saved) {}.entries.value.map { it.target })
    }
}
