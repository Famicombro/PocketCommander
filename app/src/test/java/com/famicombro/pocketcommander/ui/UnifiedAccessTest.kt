package com.famicombro.pocketcommander.ui

import com.famicombro.pocketcommander.filesystem.*
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class UnifiedAccessTest {
    private val volume = SharedVolume(File("/storage/emulated/0"), "test", false, true)
    private val android = BrowserLocation.Shared(volume, listOf("Android"))
    private val data = android.copy(segments = android.segments + "data")

    @Test fun directWinsUnlessDeniedFilteredOrMissingWriteAccess() {
        val one = com.famicombro.pocketcommander.model.FileItem(
            com.famicombro.pocketcommander.model.LocalResource("1", "one", true, null, null, null))
        assertTrue(preferAlternate(null, emptyList(), false, false))
        assertFalse(preferAlternate(emptyList(), emptyList(), true, false))
        assertFalse(preferAlternate(listOf(one), emptyList(), true, true))
        assertFalse(preferAlternate(listOf(one), listOf(one), true, false))
        assertTrue(preferAlternate(emptyList(), listOf(one), true, false))
        assertTrue(preferAlternate(emptyList(), emptyList(), false, true))
    }

    @Test fun noImplicitRootOrSecondaryVolumeAlias() {
        assertNull(data.privilegedRoute(null, false))
        assertNull(android.privilegedRoute(ReadMode.ADB, false))
        assertNull(data.copy(volume = volume.copy(primary = false)).privilegedRoute(ReadMode.ADB, false))
        assertEquals(ReadMode.SU, data.privilegedRoute(null, true)?.mode)
        assertEquals(ReadMode.SHIZUKU_ROOT, data.privilegedRoute(ReadMode.SHIZUKU_ROOT, false)?.mode)
    }

    @Test fun safRequiresMatchingAuthorityVolumeAndWholeComponents() {
        val tree = BrowserLocation.Saf("content://com.android.externalstorage.documents/tree/test", "primary:Android")
        assertTrue(tree.covers(data))
        assertFalse(tree.copy(rootId = "primary:And").covers(data))
        assertFalse(tree.copy(rootId = "1234-5678:Android").covers(data))
        assertFalse(tree.copy(treeUri = "content://other/tree/test").covers(data))
    }

    @Test fun adbPreferredAndParentReturnsToDirect() {
        val route = requireNotNull(data.privilegedRoute(ReadMode.ADB, true))
        assertEquals(ReadMode.ADB, route.mode)
        assertEquals(listOf("data"), route.parts)
        assertEquals(android, route.parent())
        assertFalse(route.isHomeRoot())
        assertEquals(FavoriteTarget.from(data), FavoriteTarget.from(route))
    }
}
