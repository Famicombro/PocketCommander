package com.famicombro.pocketcommander.ui

import com.famicombro.pocketcommander.filesystem.OperationSource
import com.famicombro.pocketcommander.filesystem.isApkFile
import com.famicombro.pocketcommander.model.DocumentResource
import com.famicombro.pocketcommander.model.FileItem
import com.famicombro.pocketcommander.model.LocalResource
import org.junit.Assert.*
import org.junit.Test

class ApkInstallationTest {
    @Test
    fun routesOnlyFilesWithApkExtensionWithEitherStorageBackend() {
        fun local(name: String, directory: Boolean = false) =
            FileItem(LocalResource(name, name, directory, null, null, null))

        assertTrue(local("Game.APK").isApkFile())
        assertTrue(safSource().item.isApkFile())
        assertFalse(local("game.apk", directory = true).isApkFile())
        assertFalse(local("game.apk.zip").isApkFile())
        assertFalse(local("game").isApkFile())
    }

    @Test
    fun settingsGrantKeepsTheOriginalSafSelectionAndRequiresContinue() {
        val source = safSource()
        val request = FileOperationDialog.InstallApk(source, allowed = false)
        assertEquals(ApkInstallStage.PERMISSION, request.stage)
        assertFalse(request.continueInstall())
        assertTrue(request.openSettings())
        assertFalse(request.openSettings())
        assertTrue(request.settingsReturned(allowed = true))
        assertEquals(ApkInstallStage.CONTINUE, request.stage)
        assertSame(source, request.source)
        assertTrue(request.continueInstall())
        assertEquals(ApkInstallStage.PREPARING, request.stage)
        assertFalse(request.continueInstall())
    }

    @Test
    fun deniedOrRevokedPermissionDoesNotStartInstaller() {
        val request = FileOperationDialog.InstallApk(safSource(), allowed = true)
        assertEquals(ApkInstallStage.PREPARING, request.stage)
        assertTrue(request.requirePermission())
        assertTrue(request.openSettings())
        assertTrue(request.settingsReturned(allowed = false))
        assertEquals(ApkInstallStage.PERMISSION, request.stage)
        assertFalse(request.continueInstall())
        assertFalse(request.settingsReturned(allowed = true))
    }

    private fun safSource() = OperationSource(
        BrowserLocation.Saf("content://example/tree/test", "test"),
        FileItem(DocumentResource("content://example/document/game", "game.apk", false,
            "application/octet-stream", 100, null, "game"))
    )
}
