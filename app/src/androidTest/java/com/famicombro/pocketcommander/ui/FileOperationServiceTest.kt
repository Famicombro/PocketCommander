package com.famicombro.pocketcommander.ui

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.famicombro.pocketcommander.MainActivity
import com.famicombro.pocketcommander.filesystem.OperationSource
import com.famicombro.pocketcommander.filesystem.OperationStorage
import com.famicombro.pocketcommander.model.FileItem
import com.famicombro.pocketcommander.model.LocalResource
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FileOperationServiceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private fun notification() = notifications.activeNotifications.singleOrNull { it.notification.channelId == "file_operations" }

    @Test
    fun backgroundAndRecreationPreserveOperationAndNotificationCancelsMove() = runBlocking {
        withConflictingMove { activity, fixture ->
            val session = requireNotNull(ForegroundFileOperations.active.value)
            val action = requireNotNull(notification()).notification.actions.single().actionIntent
            activity.moveToState(Lifecycle.State.CREATED)
            assertSame(session, ForegroundFileOperations.active.value)
            activity.moveToState(Lifecycle.State.RESUMED)
            activity.recreate()
            assertSame(session, ForegroundFileOperations.active.value)
            action.send()
            await { ForegroundFileOperations.active.value == null && notification() == null }
            fixture.assertIntact()
        }
    }

    @Test
    fun systemServiceStopCancelsAndDuplicateStartDoesNotReplaceTheOperation() = runBlocking {
        withConflictingMove { activity, fixture ->
            val session = requireNotNull(ForegroundFileOperations.active.value)
            activity.onActivity { fixture.start() }
            assertSame(session, ForegroundFileOperations.active.value)
            assertTrue(context.stopService(Intent(context, FileOperationService::class.java)))
            await { ForegroundFileOperations.active.value == null && notification() == null }
            fixture.assertIntact()
        }
    }

    @Test
    fun transferCompletesWhileActivityIsStopped() = runBlocking {
        withConflictingMove { activity, fixture ->
            activity.moveToState(Lifecycle.State.CREATED)
            withContext(Dispatchers.Main.immediate) { fixture.keepBoth() }
            await { ForegroundFileOperations.active.value == null && notification() == null }
            fixture.assertMoved()
        }
    }

    @Test
    fun directFileSelectionPublishesCombinedProgressAndPreservesSources() = runBlocking {
        val path = Files.createTempDirectory(context.filesDir.toPath(), "parallel-selection-").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val operations = BrowserOperations(context)
        val source = File(path, "source").apply { mkdir() }
        val target = File(path, "target").apply { mkdir() }
        val data = List(12) { index -> ByteArray(128 * 1024) { index.toByte() } }
        val items = data.mapIndexed { index, bytes ->
            val file = File(source, "$index.bin").apply { writeBytes(bytes) }
            OperationSource(BrowserLocation.Private(listOf(path.name, source.name)),
                FileItem(LocalResource(file.canonicalPath, file.name, false, null, file.length(), null)))
        }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                activity.onActivity {
                    operations.execute(scope, OperationStorage(context), items,
                        BrowserLocation.Private(listOf(path.name, target.name)), refresh = {})
                }
                await { operations.notice != null && ForegroundFileOperations.active.value == null }
                val progress = operations.progress.value
                assertEquals(100, progress.percent)
                assertEquals(data.size.toLong(), progress.files)
                assertEquals(data.sumOf { it.size.toLong() }, progress.bytes)
                data.forEachIndexed { index, bytes ->
                    assertArrayEquals(bytes, File(source, "$index.bin").readBytes())
                    assertArrayEquals(bytes, File(target, "$index.bin").readBytes())
                }
            }
        } finally {
            scope.cancel()
            await { ForegroundFileOperations.active.value == null }
            path.deleteRecursively()
        }
    }
    @Test
    fun parallelZipPublishesCombinedProgressThroughForegroundOperation() = runBlocking {
        val path = Files.createTempDirectory(context.filesDir.toPath(), "parallel-zip-").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val operations = BrowserOperations(context)
        val target = File(path, "target").apply { mkdir() }
        val archive = File(path, "test.zip")
        val data = List(12) { index -> ByteArray(128 * 1024) { index.toByte() } }
        java.util.zip.ZipOutputStream(archive.outputStream()).use { output ->
            data.forEachIndexed { index, bytes ->
                output.putNextEntry(java.util.zip.ZipEntry("$index.bin"))
                output.write(bytes)
                output.closeEntry()
            }
        }
        val item = OperationSource(BrowserLocation.Private(listOf(path.name)),
            FileItem(LocalResource(archive.canonicalPath, archive.name, false, null, archive.length(), null)))
        try {
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                activity.onActivity {
                    operations.extractZip(scope, OperationStorage(context), item,
                        BrowserLocation.Private(listOf(path.name, target.name)), separateFolder = false,
                        selected = null, verifyExtractedFiles = true, refresh = {})
                }
                await { operations.notice != null && ForegroundFileOperations.active.value == null }
                val progress = operations.progress.value
                assertEquals(100, progress.percent)
                assertEquals(data.size.toLong(), progress.files)
                assertEquals(data.sumOf { it.size.toLong() } * 2, progress.bytes)
                assertTrue(progress.combinedExtraction)
                data.forEachIndexed { index, bytes -> assertArrayEquals(bytes, File(target, "$index.bin").readBytes()) }
                assertTrue(archive.exists())
            }
        } finally {
            scope.cancel()
            await { ForegroundFileOperations.active.value == null }
            path.deleteRecursively()
        }
    }
    private suspend fun withConflictingMove(test: suspend (ActivityScenario<MainActivity>, MoveFixture) -> Unit) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val denied = InstrumentationRegistry.getArguments().getString("notificationsDenied") == "true"
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            val permission = android.Manifest.permission.POST_NOTIFICATIONS
            if (denied) {
                check(context.checkSelfPermission(permission) == android.content.pm.PackageManager.PERMISSION_DENIED)
            } else if (context.checkSelfPermission(permission) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                instrumentation.uiAutomation.grantRuntimePermission(context.packageName, permission)
            }
        }
        val path = Files.createTempDirectory(context.filesDir.toPath(), "background-move-").toFile()
        val fixture = MoveFixture(context, path)
        try {
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                activity.onActivity { fixture.start() }
                await { fixture.waiting && (denied || notification()?.notification?.actions?.size == 1) }
                if (denied) check(!notifications.areNotificationsEnabled())
                test(activity, fixture)
            }
        } finally {
            fixture.scope.cancel()
            await { ForegroundFileOperations.active.value == null }
            path.deleteRecursively()
        }
    }

    private suspend fun await(ready: () -> Boolean) = withTimeout(10_000) {
        while (!ready()) delay(25)
    }

    private class MoveFixture(context: Context, path: File) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        private val operations = BrowserOperations(context)
        private val storage = OperationStorage(context)
        private val sourceDir = File(path, "source").apply { mkdir() }
        private val targetDir = File(path, "target").apply { mkdir() }
        private val source = File(sourceDir, "sample.txt").apply { writeText("original") }
        private val target = File(targetDir, source.name).apply { writeText("existing") }
        val waiting get() = operations.conflict != null

        fun start() {
            val item = OperationSource(
                BrowserLocation.Private(listOf(sourceDir.parentFile!!.name, sourceDir.name)),
                FileItem(LocalResource(source.canonicalPath, source.name, false, null, null, null))
            )
            operations.execute(scope, storage, listOf(item),
                BrowserLocation.Private(listOf(targetDir.parentFile!!.name, targetDir.name)),
                move = true, refresh = {})
        }

        fun keepBoth() {
            requireNotNull(operations.conflict).answer.complete(ConflictAnswer(
                com.famicombro.pocketcommander.filesystem.ConflictChoice.KEEP_BOTH, false
            ))
        }

        fun assertMoved() {
            assertFalse(source.exists())
            assertEquals("existing", target.readText())
            assertEquals("original", File(targetDir, "sample (1).txt").readText())
        }

        fun assertIntact() {
            assertEquals("original", source.readText())
            assertEquals("existing", target.readText())
            assertEquals(listOf("sample.txt"), targetDir.list()?.toList())
        }
    }
}
