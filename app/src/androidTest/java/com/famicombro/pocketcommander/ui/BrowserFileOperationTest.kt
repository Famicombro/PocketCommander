package com.famicombro.pocketcommander.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.core.content.IntentCompat

import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.test.hasText
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.famicombro.pocketcommander.AppLanguage
import com.famicombro.pocketcommander.AppLanguageSettings
import com.famicombro.pocketcommander.ui.theme.ThemeMode
import com.famicombro.pocketcommander.ui.theme.customPalette
import com.famicombro.pocketcommander.ui.theme.ThemeStore
import com.famicombro.pocketcommander.ui.theme.PocketCommanderTheme
import androidx.compose.runtime.Composable
import com.famicombro.pocketcommander.R
import com.famicombro.pocketcommander.filesystem.FileSystemService
import com.famicombro.pocketcommander.filesystem.OperationSource
import com.famicombro.pocketcommander.filesystem.OperationStorage
import com.famicombro.pocketcommander.filesystem.SharedAccessStatus
import com.famicombro.pocketcommander.input.AndroidInputAdapter
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.FileTime
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

@RunWith(AndroidJUnit4::class)
class BrowserFileOperationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private lateinit var fixture: File
    private lateinit var browser: BrowserViewModel
    private var previousLanguage: AppLanguage? = null
    private val source get() = File(fixture, "source/sample.txt")
    private val destination get() = File(fixture, "destination/sample.txt")

    @After
    fun removeFixture() {
        if (::fixture.isInitialized) fixture.deleteRecursively()
        previousLanguage?.let { language ->
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            instrumentation.runOnMainSync { AppLanguageSettings.select(instrumentation.targetContext, language) }
        }
    }

    @Test
    fun toolbarWrapsAndPanelsRemainIndependentInSingleLightMode() = verifyToolbarCycle(ThemeMode.LIGHT, DisplayMode.SINGLE)

    @Test
    fun toolbarWrapsAndPanelsRemainIndependentInDualDarkMode() = verifyToolbarCycle(ThemeMode.DARK, DisplayMode.DUAL)

    private fun verifyToolbarCycle(theme: ThemeMode, display: DisplayMode) {
        showBrowser(theme = theme)
        compose.runOnIdle { browser.setDisplay(display) }
        val resources = requireNotNull(AppLanguageSettings.resources)
        press(KeyEvent.KEYCODE_BUTTON_START)
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        press(KeyEvent.KEYCODE_BUTTON_A)
        waitForText(resources.getString(R.string.appearance_title))
        press(KeyEvent.KEYCODE_BUTTON_B)
        press(KeyEvent.KEYCODE_BUTTON_B)
        press(KeyEvent.KEYCODE_BUTTON_START)
        press(KeyEvent.KEYCODE_BUTTON_A)
        waitForText(resources.getString(R.string.appearance_title))
        press(KeyEvent.KEYCODE_BUTTON_B)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        press(KeyEvent.KEYCODE_BUTTON_A)
        compose.waitUntil(8_000) { browser.state.value.first.location == BrowserLocation.Home }
        press(KeyEvent.KEYCODE_BUTTON_START)
        press(KeyEvent.KEYCODE_BUTTON_R1)
        compose.runOnIdle { assertEquals(PanelId.SECOND, browser.state.value.active) }
        press(KeyEvent.KEYCODE_BUTTON_L1)
        compose.runOnIdle { assertEquals(PanelId.FIRST, browser.state.value.active) }
        for (id in listOf(PanelId.SECOND, PanelId.FIRST)) {
            compose.onNodeWithContentDescription(resources.getString(R.string.browser_panel_name,
                resources.getString(id.shortName))).performClick()
            compose.runOnIdle { assertEquals(id, browser.state.value.active) }
        }
    }

    @Test fun toolbarMenuReturnHasNoNativeFocusInLightTheme() = verifyToolbarFocus(ThemeMode.LIGHT)

    @Test fun toolbarMenuReturnHasNoNativeFocusInDarkTheme() = verifyToolbarFocus(ThemeMode.DARK)

    private fun verifyToolbarFocus(theme: ThemeMode) {
        showBrowser(theme = theme)
        val resources = requireNotNull(AppLanguageSettings.resources)
        val labels = listOf(R.string.home_title, R.string.favorite_menu, R.string.browser_search,
            R.string.browser_display, R.string.browser_settings).map(resources::getString) +
            PanelId.entries.map { resources.getString(R.string.browser_panel_name, resources.getString(it.shortName)) }
        fun assertToolbarFocusAbsent() {
            for (label in labels) {
                val config = compose.onNodeWithContentDescription(label).fetchSemanticsNode().config
                assertFalse(config.contains(SemanticsProperties.Focused) && config[SemanticsProperties.Focused])
            }
        }
        compose.onNodeWithContentDescription(resources.getString(R.string.home_title)).performClick()
        compose.waitUntil(8_000) { browser.state.value.first.location == BrowserLocation.Home }
        press(KeyEvent.KEYCODE_BUTTON_START)
        repeat(3) { press(KeyEvent.KEYCODE_DPAD_RIGHT) }
        press(KeyEvent.KEYCODE_BUTTON_A)
        waitForText(resources.getString(R.string.browser_display_panels))
        press(KeyEvent.KEYCODE_BUTTON_B)
        assertToolbarFocusAbsent()
        press(KeyEvent.KEYCODE_BUTTON_B)
        assertToolbarFocusAbsent()
        compose.onNodeWithContentDescription(resources.getString(R.string.browser_settings)).performClick()
        waitForText(resources.getString(R.string.appearance_title))
        press(KeyEvent.KEYCODE_BUTTON_B)
        assertToolbarFocusAbsent()
    }

    @Test
    fun themePathPickerCancelsExportsReplacesAndImports() {
        showBrowser(theme = ThemeMode.NORD) {
            File(source.parentFile, "Mint.pctheme").writeText("original")
        }
        val target = File(source.parentFile, "Mint.pctheme")
        val initial = compose.runOnIdle { browser.state.value.first.cursorId }
        fun tap(text: String) = compose.onNodeWithText(text).performScrollTo().performClick()
        compose.onNodeWithContentDescription(requireNotNull(AppLanguageSettings.resources).getString(R.string.browser_settings)).performClick()
        tap("Оформление")
        tap("Тема")
        tap("Пользовательские темы")
        tap("Импорт .pctheme")
        waitForFile(target.name)
        compose.onNode(fileName(source.name)).assertDoesNotExist()
        press(KeyEvent.KEYCODE_BUTTON_B)
        waitForText("Пользовательские темы")
        assertEquals("original", target.readText())
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        press(KeyEvent.KEYCODE_BUTTON_A)
        waitForText("Выберите папку назначения")
        compose.onNodeWithText("Выбрать эту папку", substring = true).performClick()
        enterName("Mint")
        waitForText("Конфликт имён")
        assertEquals("original", target.readText())
        tap("Заменить")
        compose.waitUntil(8_000) { target.readText().startsWith("{") }
        waitForText("Пользовательские темы")
        tap("Импорт .pctheme")
        waitForFile(target.name)
        compose.onNode(fileName(target.name)).performClick()
        compose.waitUntil(8_000) { browser.savedThemes.value.size == 1 }
        waitForText("Пользовательские темы")
        compose.runOnIdle {
            assertEquals(initial, browser.state.value.first.cursorId)
            assertEquals(ThemeMode.NORD.customPalette()!!.first.surface, browser.savedThemes.value.single().palette.scheme.surface)
        }
    }

    @Test
    fun appearanceMenuKeepsCurrentPageAndPanelStateWhenThemeChanges() {
        showBrowser()
        press(KeyEvent.KEYCODE_BUTTON_Y)
        val resources = requireNotNull(AppLanguageSettings.resources)
        compose.onNodeWithContentDescription(resources.getString(R.string.browser_settings)).performClick()
        waitForText(resources.getString(R.string.appearance_title))
        compose.onNodeWithText(resources.getString(R.string.appearance_title)).performClick()
        compose.onNodeWithText(resources.getString(R.string.panel_rounding)).assertExists()
        compose.onNodeWithText(resources.getString(R.string.theme_title)).performClick()
        compose.onNodeWithText(resources.getString(R.string.theme_standard)).performClick()
        val before = compose.runOnIdle { browser.state.value }
        compose.onNodeWithText(resources.getString(R.string.theme_system)).assertIsSelected()
        compose.onNodeWithText(resources.getString(R.string.theme_dark)).performClick()
        compose.onNodeWithText(resources.getString(R.string.theme_dark)).assertIsSelected()
        compose.runOnIdle {
            assertEquals(ThemeMode.DARK, browser.themeMode.value)
            assertSame(before, browser.state.value)
        }
        press(KeyEvent.KEYCODE_DPAD_UP)
        press(KeyEvent.KEYCODE_BUTTON_A)
        compose.onNodeWithText(resources.getString(R.string.theme_light)).assertIsSelected()
        compose.runOnIdle {
            assertEquals(ThemeMode.LIGHT, browser.themeMode.value)
            assertSame(before, browser.state.value)
        }
    }

    @Test
    fun themeCategoriesRestoreActiveCursorAndOpenOfflineCredits() {
        showBrowser()
        val resources = requireNotNull(AppLanguageSettings.resources)
        fun row(id: Int) = compose.onNodeWithText(resources.getString(id))
        fun back() = press(KeyEvent.KEYCODE_BUTTON_B)
        fun accept() = press(KeyEvent.KEYCODE_BUTTON_A)
        compose.onNodeWithContentDescription(resources.getString(R.string.browser_settings)).performClick()
        row(R.string.appearance_title).performClick()
        row(R.string.theme_title).performClick()
        row(R.string.theme_lights).performClick()
        accept()
        row(R.string.theme_pzdt_light).assertIsSelected()
        back()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        accept()
        accept()
        row(R.string.theme_pzdt_dark).assertIsSelected()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        accept()
        row(R.string.theme_dmg_01).assertIsSelected()
        back()
        back()
        row(R.string.theme_dmg_01).assertExists()
        accept()
        accept()
        press(KeyEvent.KEYCODE_DPAD_UP)
        accept()
        row(R.string.theme_pzdt_dark).assertIsSelected()
        back()
        back()
        back()
        row(R.string.theme_credits).performScrollTo().performClick()
        row(R.string.theme_mit).performClick()
        compose.onNodeWithText("Copyright (c) 2011 Ethan Schoonover", substring = true).assertExists()
        back()
        row(R.string.theme_apache).performClick()
        compose.onNodeWithText("Version 2.0, January 2004", substring = true).assertExists()
    }

    @Test
    fun touchCopyPastePropertiesAndConfirmedDeleteChangeTheRealFixture() {
        val sourceTime = FileTime.fromMillis(1_750_000_000_000)
        showBrowser { Files.setLastModifiedTime(source.toPath(), sourceTime) }
        compose.onNode(fileName(source.name)).performTouchInput { longClick() }
        choose(ContextCommand.COPY)
        assertFalse(destination.exists())

        press(KeyEvent.KEYCODE_BUTTON_R1)
        openContext()
        choose(ContextCommand.PASTE)
        awaitSuccess()
        assertEquals("synthetic", destination.readText())
        assertEquals("synthetic", source.readText())
        assertEquals(sourceTime, Files.getLastModifiedTime(destination.toPath()))

        openDestinationItem()
        choose(ContextCommand.PROPERTIES)
        waitForText("Имя: sample.txt")
        compose.onNodeWithText("Размер: 9 B").assertExists()
        val attributes = compose.runOnIdle { browser.operations.dialog as FileOperationDialog.Message }
        assertTrue(attributes.lines.any { it.startsWith("Дата изменения:") && !it.endsWith("Недоступно") })
        press(KeyEvent.KEYCODE_BUTTON_B)

        openDestinationItem()
        choose(ContextCommand.DELETE)
        waitForText("Объекты будут удалены безвозвратно.")
        press(KeyEvent.KEYCODE_BUTTON_B)
        assertTrue(destination.exists())
        choose(ContextCommand.DELETE)
        waitForText("Объекты будут удалены безвозвратно.")
        compose.onNodeWithText("Удалить").performClick()
        awaitSuccess()
        compose.waitUntil(5_000) { browser.state.value.second.files.isEmpty() }
        assertFalse(destination.exists())
        assertTrue(source.exists())
    }

    @Test
    fun physicalOpenCutsAndPastesWhileContextActionTransfersToTheOtherPanel() {
        showBrowser()
        openContext()
        focusContextIcon(ContextCommand.COPY)
        var previousNotice = compose.runOnIdle { browser.operations.notice }
        press(KeyEvent.KEYCODE_BUTTON_X, heldRepeat = true)
        awaitSuccess(previous = previousNotice)
        assertTrue(source.exists())
        assertEquals("synthetic", destination.readText())
        compose.runOnIdle { assertNull(browser.operations.buffer) }

        // Use the real delete command to free the destination for the following moves.
        press(KeyEvent.KEYCODE_BUTTON_R1)
        openDestinationItem()
        choose(ContextCommand.DELETE)
        press(KeyEvent.KEYCODE_DPAD_UP)
        previousNotice = compose.runOnIdle { browser.operations.notice }
        press(KeyEvent.KEYCODE_BUTTON_A)
        awaitSuccess(previous = previousNotice)
        press(KeyEvent.KEYCODE_BUTTON_L1)

        openContext()
        focusContextIcon(ContextCommand.MOVE)
        previousNotice = compose.runOnIdle { browser.operations.notice }
        press(KeyEvent.KEYCODE_BUTTON_X)
        awaitSuccess(previous = previousNotice)
        assertFalse(source.exists())
        assertEquals("synthetic", destination.readText())
        assertEquals(PanelId.FIRST, browser.state.value.active)

        press(KeyEvent.KEYCODE_BUTTON_R1)
        openDestinationItem()
        focusContextIcon(ContextCommand.MOVE)
        press(KeyEvent.KEYCODE_BUTTON_A, heldRepeat = true)
        compose.waitUntil(8_000) { browser.operations.buffer?.move == true }
        assertTrue(destination.exists())
        assertFalse(source.exists())

        press(KeyEvent.KEYCODE_BUTTON_L1)
        openContext()
        focusContextIcon(ContextCommand.PASTE)
        previousNotice = compose.runOnIdle { browser.operations.notice }
        press(KeyEvent.KEYCODE_BUTTON_A)
        awaitSuccess(previous = previousNotice)
        assertFalse(destination.exists())
        assertEquals("synthetic", source.readText())
        compose.runOnIdle { assertNull(browser.operations.buffer) }
    }

    @Test
    fun factoryHotkeysUseTheRealBrowserOperationsAndKeepTheClipboardIndependent() {
        showBrowser()
        pressChord(KeyEvent.KEYCODE_BUTTON_R2, KeyEvent.KEYCODE_BUTTON_X)
        compose.runOnIdle { assertEquals(1, browser.state.value.first.selectedIds.size) }
        pressChord(KeyEvent.KEYCODE_BUTTON_R2, KeyEvent.KEYCODE_BUTTON_B)
        compose.runOnIdle { assertTrue(browser.state.value.first.selectedIds.isEmpty()) }
        pressChord(KeyEvent.KEYCODE_BUTTON_R2, KeyEvent.KEYCODE_DPAD_DOWN)
        waitForText("Имя: sample.txt")
        press(KeyEvent.KEYCODE_BUTTON_B)

        pressChord(KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_DPAD_UP)
        enterName("renamed.txt")
        waitForText("Новое имя: renamed.txt")
        val renamed = File(source.parentFile, "renamed.txt")
        compose.waitUntil(5_000) { renamed.exists() && browser.state.value.first.status == ReadStatus.READY }
        pressChord(KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_DPAD_DOWN)
        waitForText("Объекты будут удалены безвозвратно.")
        press(KeyEvent.KEYCODE_BUTTON_B)
        assertTrue(renamed.exists())

        pressChord(KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_BUTTON_Y)
        awaitSuccess()
        val copied = File(destination.parentFile, renamed.name)
        assertEquals("synthetic", copied.readText())
        compose.runOnIdle { assertNull(browser.operations.buffer) }

        press(KeyEvent.KEYCODE_BUTTON_R1)
        compose.waitUntil(5_000) { browser.state.value.second.status == ReadStatus.READY }
        compose.runOnIdle { browser.setCursor(PanelId.SECOND, "file:${copied.canonicalPath}") }
        pressChord(KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_DPAD_DOWN)
        waitForText("Объекты будут удалены безвозвратно.")
        press(KeyEvent.KEYCODE_DPAD_UP)
        press(KeyEvent.KEYCODE_BUTTON_A)
        compose.waitUntil(5_000) { !copied.exists() && browser.state.value.first.status == ReadStatus.READY }

        press(KeyEvent.KEYCODE_BUTTON_L1)
        compose.runOnIdle { browser.setCursor(PanelId.FIRST, "file:${renamed.canonicalPath}") }
        pressChord(KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_BUTTON_X)
        compose.waitUntil(5_000) { copied.exists() && !renamed.exists() && browser.state.value.second.status == ReadStatus.READY }
        compose.runOnIdle { assertNull(browser.operations.buffer) }
        press(KeyEvent.KEYCODE_BUTTON_R1)
        compose.runOnIdle { browser.setCursor(PanelId.SECOND, "file:${copied.canonicalPath}") }
        openContext()
        choose(ContextCommand.MOVE)
        press(KeyEvent.KEYCODE_BUTTON_L1)
        pressChord(KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_BUTTON_A)
        compose.waitUntil(5_000) { renamed.exists() && !copied.exists() && browser.state.value.first.status == ReadStatus.READY }
        pressChord(KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_BUTTON_B)
        enterName("new-folder")
        compose.waitUntil(5_000) { File(source.parentFile, "new-folder").isDirectory }
    }

    @Test
    fun switchingFromTouchToGamepadOpensPropertiesForTheCurrentRow() {
        showBrowser {
            File(source.parentFile, "Game").mkdir()
            File(source.parentFile, "Game/inside.txt").writeText("fixture")
        }
        compose.onNodeWithText("Game").performClick()
        waitForFile("inside.txt")
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        pressChord(KeyEvent.KEYCODE_BUTTON_R2, KeyEvent.KEYCODE_DPAD_DOWN)
        waitForText("Имя: inside.txt")
    }

    @Test
    fun practiceCommandsCannotMutateEvenExistingFixturePaths() {
        val simulated = mutableListOf<ContextCommand>()
        showBrowser(BrowserPracticeMode(report = { _, _, _ -> }, onCommand = { simulated.add(it) }))
        openContext()
        press(KeyEvent.KEYCODE_BUTTON_X)
        compose.onNodeWithTag("file-context-menu").assertExists()
        compose.runOnIdle { assertTrue(simulated.isEmpty()) }
        choose(ContextCommand.COPY)
        openContext()
        choose(ContextCommand.DELETE)
        compose.runOnIdle {
            assertEquals(listOf(ContextCommand.COPY, ContextCommand.DELETE), simulated)
            assertNull(browser.operations.buffer)
            assertNull(browser.operations.dialog)
        }
        assertTrue(source.exists())
        assertFalse(destination.exists())
    }

    @Test
    fun fractionalModificationTimesDoNotRejectFolderPropertiesOrDeletion() {
        lateinit var folder: File
        showBrowser {
            folder = File(source.parentFile, "Games")
            check(folder.mkdir())
            val nested = File(folder, "Nested/Deeper")
            check(nested.mkdirs())
            File(nested, "nested.bin").writeBytes(byteArrayOf(1, 2, 3, 4))
            val modified = FileTime.fromMillis(1_750_000_000_321)
            Files.setLastModifiedTime(folder.toPath(), modified)
            Files.setLastModifiedTime(source.toPath(), modified)
        }
        // The folder changed after it was listed, so properties must read its current contents.
        File(folder, "more.bin").writeBytes(byteArrayOf(5, 6))
        Files.setLastModifiedTime(folder.toPath(), FileTime.fromMillis(1_750_000_005_321))
        compose.onNodeWithText("Games").performTouchInput { longClick() }
        choose(ContextCommand.PROPERTIES)
        waitForText("Закрыть")
        val properties = compose.runOnIdle { browser.operations.dialog as FileOperationDialog.Message }
        assertTrue(properties.lines.joinToString("\n"), properties.lines.containsAll(
            listOf("Общий размер: 6 B", "Файлов: 2", "Вложенных папок: 2", "Тип: Папка")
        ))
        assertTrue(properties.lines.any { it.startsWith("Дата изменения:") && !it.endsWith("Недоступно") })
        press(KeyEvent.KEYCODE_BUTTON_B)

        compose.onNode(fileName(source.name)).performTouchInput { longClick() }
        choose(ContextCommand.DELETE)
        press(KeyEvent.KEYCODE_DPAD_UP)
        press(KeyEvent.KEYCODE_BUTTON_A)
        awaitSuccess()
        assertFalse(source.exists())
        assertTrue(folder.exists())
    }

    @Test
    fun folderPropertiesSkipSymbolicLinksAndKeepTheAccessibleTotals() {
        showBrowser {
            val folder = File(source.parentFile, "Games")
            check(folder.mkdir())
            File(folder, "visible.bin").writeBytes(byteArrayOf(1, 2, 3))
            Files.createSymbolicLink(File(folder, "outside.txt").toPath(), source.toPath())
        }
        compose.onNodeWithText("Games").performTouchInput { longClick() }
        choose(ContextCommand.PROPERTIES)
        waitForText("Закрыть")
        val properties = compose.runOnIdle { browser.operations.dialog as FileOperationDialog.Message }
        assertTrue(properties.lines.joinToString("\n"), properties.lines.containsAll(
            listOf("Общий размер: 3 B", "Файлов: 1", "Вложенных папок: 0",
                "Неполный результат. Учтены только доступные сведения.")
        ))
    }

    @Test
    fun sameDirectoryCopyRetriesOccupiedNamesForGroupAndQuickCopy() {
        lateinit var folder: File
        lateinit var reserved: File
        showBrowser(sameDirectory = true) {
            folder = File(source.parentFile, "Games")
            check(folder.mkdir())
            File(folder, "nested.bin").writeText("inside")
            reserved = File(source.parentFile, "sample (1).txt").apply { writeText("keep") }
        }
        press(KeyEvent.KEYCODE_BUTTON_Y)
        val selectFolder = requireNotNull(AppLanguageSettings.resources).getString(R.string.browser_select_item, folder.name)
        compose.onNodeWithContentDescription(selectFolder).performClick()
        openContext()
        awaitCommand(ContextCommand.MOVE)
        val bounds = compose.onNodeWithTag("file-context-menu").getUnclippedBoundsInRoot()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals(bounds, compose.onNodeWithTag("file-context-menu").getUnclippedBoundsInRoot())
        choose(ContextCommand.COPY)
        openContext()
        choose(ContextCommand.PASTE)
        waitForText("Конфликт имён")
        compose.onNodeWithText("Заменить").assertIsNotEnabled()
        assertFalse(File(source.parentFile, "sample (2).txt").exists())
        assertFalse(File(source.parentFile, "Games (1)").exists())
        press(KeyEvent.KEYCODE_BUTTON_Y)
        press(KeyEvent.KEYCODE_BUTTON_A)
        awaitSuccess(count = 2)
        assertEquals("keep", reserved.readText())
        assertEquals("synthetic", File(source.parentFile, "sample (2).txt").readText())
        assertEquals("inside", File(source.parentFile, "Games (1)/nested.bin").readText())

        // A successful copy clears the copied selection; select the originals again.
        val selectSource = requireNotNull(AppLanguageSettings.resources).getString(R.string.browser_select_item, source.name)
        compose.onNodeWithContentDescription(selectSource).performClick()
        compose.onNodeWithContentDescription(selectFolder).performClick()
        openContext()
        awaitCommand(ContextCommand.MOVE)
        compose.onNodeWithTag("context-row-COPY").performTouchInput { longClick() }
        waitForText("Конфликт имён")
        press(KeyEvent.KEYCODE_BUTTON_Y)
        press(KeyEvent.KEYCODE_BUTTON_A)
        awaitSuccess(count = 2)
        assertEquals("synthetic", File(source.parentFile, "sample (3).txt").readText())
        assertEquals("inside", File(source.parentFile, "Games (2)/nested.bin").readText())

        openContext()
        awaitCommand(ContextCommand.MOVE)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        press(KeyEvent.KEYCODE_BUTTON_X)
        compose.onNodeWithTag("file-context-menu").assertExists()
        assertTrue(source.exists())
        assertFalse(File(source.parentFile, "sample (4).txt").exists())
    }

    @Test
    fun deleteRejectsAFileChangedAfterItWasListed() {
        showBrowser()
        openContext()
        choose(ContextCommand.DELETE)
        source.appendText(" changed")
        press(KeyEvent.KEYCODE_DPAD_UP)
        press(KeyEvent.KEYCODE_BUTTON_A)
        waitForText("Не выполнено: 1 из 1")
        val notice = compose.runOnIdle { requireNotNull(browser.operations.notice) }
        assertEquals(4_000L, notice.durationMillis)
        compose.onNodeWithText("Закрыть").assertDoesNotExist()
        press(KeyEvent.KEYCODE_BUTTON_R1)
        assertEquals(PanelId.SECOND, browser.state.value.active)
        compose.waitUntil(6_000) { browser.operations.notice == null }
        assertEquals("synthetic changed", source.readText())
    }

    @Test
    fun physicalNavigationWrapsInRealMenuAndDeleteNoticeLeavesBrowserInteractive() {
        showBrowser()
        openContext()
        awaitCommand(ContextCommand.DELETE)
        repeat(2) { press(KeyEvent.KEYCODE_DPAD_LEFT) }
        press(KeyEvent.KEYCODE_BUTTON_A)
        waitForText("Объекты будут удалены безвозвратно.")
        press(KeyEvent.KEYCODE_BUTTON_B)
        focusContextIcon(ContextCommand.DELETE)
        repeat(2) { press(KeyEvent.KEYCODE_DPAD_RIGHT) }
        compose.onNodeWithTag("context-row-COPY").assertIsSelected()
        press(KeyEvent.KEYCODE_BUTTON_A)
        compose.waitUntil(8_000) { browser.operations.buffer != null }
        assertFalse(requireNotNull(compose.runOnIdle { browser.operations.buffer }).move)

        openContext()
        awaitCommand(ContextCommand.DELETE)
        repeat(2) { press(KeyEvent.KEYCODE_DPAD_LEFT) }
        press(KeyEvent.KEYCODE_BUTTON_A)
        waitForText("Объекты будут удалены безвозвратно.")
        compose.runOnIdle { assertFalse(browser.operations.confirmFocused) }
        press(KeyEvent.KEYCODE_DPAD_UP)
        compose.runOnIdle { assertTrue(browser.operations.confirmFocused) }
        press(KeyEvent.KEYCODE_BUTTON_A)
        awaitSuccess()
        assertFalse(source.exists())
        val notice = compose.runOnIdle { requireNotNull(browser.operations.notice) }
        assertEquals(2_000L, notice.durationMillis)
        compose.onNodeWithText("Закрыть").assertDoesNotExist()
        press(KeyEvent.KEYCODE_BUTTON_R1)
        assertEquals(PanelId.SECOND, browser.state.value.active)
        compose.onNodeWithContentDescription(requireNotNull(AppLanguageSettings.resources).getString(R.string.favorite_menu)).performClick()
        compose.onNodeWithText(requireNotNull(AppLanguageSettings.resources).getString(R.string.favorite_menu)).assertExists()
        compose.waitUntil(4_000) { browser.operations.notice == null }
    }

    @Test
    fun partialCopyShowsFourSecondNoticeAndKeepsBothExistingAndNewFiles() {
        val extra = "extra.txt"
        showBrowser {
            destination.writeText("existing")
            File(source.parentFile, extra).writeText("new")
        }
        press(KeyEvent.KEYCODE_BUTTON_Y)
        val selectExtra = requireNotNull(AppLanguageSettings.resources).getString(R.string.browser_select_item, extra)
        compose.onNodeWithContentDescription(selectExtra).performClick()
        openContext()
        choose(ContextCommand.COPY)
        press(KeyEvent.KEYCODE_BUTTON_R1)
        openContext()
        choose(ContextCommand.PASTE)
        waitForText("Конфликт имён")
        press(KeyEvent.KEYCODE_BUTTON_L1)
        assertEquals(PanelId.SECOND, browser.state.value.active)
        press(KeyEvent.KEYCODE_BUTTON_A, heldRepeat = true)
        waitForText("Успешно: 1 из 2")
        waitForText("Пропущено: 1")
        val notice = compose.runOnIdle { requireNotNull(browser.operations.notice) }
        assertEquals(4_000L, notice.durationMillis)
        compose.onNodeWithText("Закрыть").assertDoesNotExist()
        assertEquals("existing", destination.readText())
        assertEquals("new", File(destination.parentFile, extra).readText())
        compose.waitUntil(6_000) { browser.operations.notice == null }
    }

    @Test
    fun applyToAllKeepsBothFilesInQuickGroupCopy() {
        val extra = "extra.txt"
        showBrowser {
            destination.writeText("old")
            File(source.parentFile, extra).writeText("new extra")
            File(destination.parentFile, extra).writeText("old extra")
        }
        openContext()
        choose(ContextCommand.COPY)
        val buffer = compose.runOnIdle { requireNotNull(browser.operations.buffer) }
        openContext()
        choose(ContextCommand.SELECT_ALL)
        openContext()
        awaitCommand(ContextCommand.MOVE)
        compose.onNodeWithTag("context-row-COPY").performTouchInput { longClick() }
        waitForText("Конфликт имён")
        press(KeyEvent.KEYCODE_BUTTON_Y)
        compose.onNodeWithText("Сохранить оба").performScrollTo().performClick()
        awaitSuccess(count = 2)
        compose.runOnIdle { assertEquals(buffer, browser.operations.buffer) }
        assertEquals("old", destination.readText())
        assertEquals("synthetic", File(destination.parentFile, "sample (1).txt").readText())
        assertEquals("old extra", File(destination.parentFile, extra).readText())
        assertEquals("new extra", File(destination.parentFile, "extra (1).txt").readText())
        compose.onNodeWithText("Конфликт имён").assertDoesNotExist()
    }

    @Test
    fun backAtConflictCancelsRemainderAndKeepsCompletedMove() {
        showBrowser {
            destination.writeText("old")
            File(source.parentFile, "aaa.txt").writeText("move first")
        }
        openContext()
        choose(ContextCommand.SELECT_ALL)
        openContext()
        awaitCommand(ContextCommand.MOVE)
        compose.onNodeWithTag("context-row-MOVE").performTouchInput { longClick() }
        waitForText("Конфликт имён")
        press(KeyEvent.KEYCODE_BUTTON_B)
        waitForText("Прервать операцию?")
        compose.runOnIdle {
            val running = browser.operations.dialog as FileOperationDialog.Running
            assertTrue(running.asking)
            assertFalse(running.interruptFocused)
        }
        press(KeyEvent.KEYCODE_DPAD_UP)
        press(KeyEvent.KEYCODE_BUTTON_A)
        waitForText("Успешно: 1 из 2")
        assertEquals("old", destination.readText())
        assertEquals("synthetic", source.readText())
        assertEquals("move first", File(destination.parentFile, "aaa.txt").readText())
        assertFalse(File(source.parentFile, "aaa.txt").exists())
    }

    @Test
    fun cursorMovesToNextObjectAfterDeletingTheCurrentFile() {
        lateinit var next: File
        showBrowser {
            File(source.parentFile, "aaa.txt").writeText("previous")
            next = File(source.parentFile, "zzz.txt").apply { writeText("next") }
        }
        openContext()
        choose(ContextCommand.DELETE)
        press(KeyEvent.KEYCODE_DPAD_UP)
        press(KeyEvent.KEYCODE_BUTTON_A)
        awaitSuccess()
        val expected = "file:${next.canonicalPath}"
        compose.waitUntil(5_000) { browser.state.value.first.cursorId == expected }
        assertFalse(source.exists())
    }

    @Test
    fun selectAllAndClearFromRealContextMenuKeepTheCursor() {
        showBrowser { File(source.parentFile, "Games").mkdir() }
        val cursor = browser.state.value.first.cursorId
        val ids = browser.state.value.first.files.map { it.resource.id }.toSet()
        openContext()
        choose(ContextCommand.SELECT_ALL)
        compose.runOnIdle {
            assertEquals(2, ids.size)
            assertEquals(ids, browser.state.value.first.selectedIds)
            assertEquals(cursor, browser.state.value.first.cursorId)
            assertTrue(browser.state.value.second.selectedIds.isEmpty())
        }
        openContext()
        choose(ContextCommand.CLEAR_SELECTION)
        compose.runOnIdle {
            assertTrue(browser.state.value.first.selectedIds.isEmpty())
            assertEquals(cursor, browser.state.value.first.cursorId)
        }
    }

    @Test
    fun holdSelectSelectsAllOnlyWithoutOtherInputAndReleaseKeepsSelection() {
        showBrowser {
            File(source.parentFile, "Games").mkdir()
            File(source.parentFile, "zzz.txt").writeText("next")
        }
        var start = SystemClock.uptimeMillis()
        compose.runOnIdle { dispatchKey(KeyEvent.KEYCODE_BUTTON_Y, KeyEvent.ACTION_DOWN, start) }
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.waitUntil(4_000) { SystemClock.uptimeMillis() >= start + 2_700 }
        compose.runOnIdle {
            assertEquals(2, browser.state.value.first.selectedIds.size)
            dispatchKey(KeyEvent.KEYCODE_BUTTON_Y, KeyEvent.ACTION_UP, start)
        }
        openContext()
        choose(ContextCommand.CLEAR_SELECTION)
        start = SystemClock.uptimeMillis()
        compose.runOnIdle { dispatchKey(KeyEvent.KEYCODE_BUTTON_Y, KeyEvent.ACTION_DOWN, start) }
        compose.waitUntil(3_800) { browser.state.value.first.selectedIds.size == 3 }
        compose.runOnIdle {
            assertTrue(SystemClock.uptimeMillis() >= start + 2_500)
            dispatchKey(KeyEvent.KEYCODE_BUTTON_Y, KeyEvent.ACTION_UP, start)
            assertEquals(3, browser.state.value.first.selectedIds.size)
        }
    }

    @Test
    fun gamepadKeepsEachContextRowFullyVisibleInAShortBrowserWindow() {
        showBrowser(windowHeight = 250.dp)
        press(KeyEvent.KEYCODE_BUTTON_Y)
        openContext()
        awaitCommand(ContextCommand.MOVE)
        val commands = listOf(ContextCommand.CREATE_FOLDER, ContextCommand.RENAME, ContextCommand.SELECT_ALL,
            ContextCommand.SELECT_EXTENSION, ContextCommand.CLEAR_SELECTION, ContextCommand.OPEN_WITH,
            ContextCommand.SHARE, ContextCommand.ADD_FAVORITE, ContextCommand.ARCHIVER)
        val initial = compose.onNodeWithTag("file-context-menu").getUnclippedBoundsInRoot()
        val viewport = compose.onNodeWithTag("file-context-commands")
        val last = commands.last()
        assertTrue(compose.onAllNodesWithTag("context-row-${last.name}").fetchSemanticsNodes().isEmpty())

        fun assertFullyVisible(command: ContextCommand) {
            val tag = "context-row-${command.name}"
            val row = compose.onNodeWithTag(tag)
            compose.waitUntil(4_000) {
                if (compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty()) false
                else {
                    val bounds = row.getUnclippedBoundsInRoot()
                    val visible = viewport.getUnclippedBoundsInRoot()
                    bounds.top >= visible.top - 1.dp && bounds.bottom <= visible.bottom + 1.dp
                }
            }
            row.assertIsSelected()
            val bounds = compose.onNodeWithTag("file-context-menu").getUnclippedBoundsInRoot()
            assertEquals(initial.bottom - initial.top, bounds.bottom - bounds.top)
        }

        for (command in commands) {
            press(KeyEvent.KEYCODE_DPAD_DOWN)
            assertFullyVisible(command)
        }
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertFullyVisible(last)

        viewport.performTouchInput { swipeDown() }
        compose.waitUntil(4_000) {
            val rows = compose.onAllNodesWithTag("context-row-${last.name}").fetchSemanticsNodes()
            rows.isEmpty() || compose.onNodeWithTag("context-row-${last.name}").getUnclippedBoundsInRoot().bottom >
                viewport.getUnclippedBoundsInRoot().bottom
        }
        press(KeyEvent.KEYCODE_DPAD_UP)
        assertFullyVisible(commands[commands.lastIndex - 1])
    }

    @Test
    fun createsFolderInEmptyDirectoryAndRejectsBadNamesAndConflicts() {
        showBrowser()
        press(KeyEvent.KEYCODE_BUTTON_R1)
        openContext()
        choose(ContextCommand.CREATE_FOLDER)
        enterName("../escape")
        waitForText("Недопустимое имя файла")
        enterName("Created")
        waitForText("Папка создана: Created")
        val created = File(destination.parentFile, "Created")
        val row = "file:${created.canonicalPath}"
        compose.waitUntil(5_000) { browser.state.value.second.cursorId == row }
        assertTrue(created.isDirectory)
        openContext()
        choose(ContextCommand.CREATE_FOLDER)
        enterName("Created")
        waitForText("Объект с таким именем уже существует.")
        enterName("Created again")
        waitForText("Папка создана: Created again")
        assertTrue(File(destination.parentFile, "Created again").isDirectory)
        assertTrue(created.isDirectory)
        assertFalse(File(fixture, "escape").exists())
    }

    @Test
    fun renamingFileWarnsAboutExtensionAndRemapsSelectionAndCursor() {
        showBrowser {
            File(source.parentFile, "existing.txt").writeText("preserve")
        }
        press(KeyEvent.KEYCODE_BUTTON_Y)
        openContext()
        choose(ContextCommand.RENAME)
        compose.runOnIdle {
            val editor = browser.operations.dialog as FileOperationDialog.Name
            assertEquals(6, editor.value.selection.end)
            assertEquals("sample.txt", editor.value.text)
        }
        compose.onNode(hasSetTextAction()).performTextReplacement("existing.txt")
        compose.runOnIdle {
            assertEquals("existing.txt", (browser.operations.dialog as FileOperationDialog.Name).value.text)
        }
        compose.onNodeWithText("Подтвердить").performClick()
        waitForText("Объект с таким именем уже существует.")
        assertEquals("preserve", File(source.parentFile, "existing.txt").readText())
        assertTrue(source.exists())
        enterName("Sample.md")
        waitForText("Расширение файла изменится.")
        press(KeyEvent.KEYCODE_BUTTON_A)
        assertTrue(source.exists())
        enterName("Sample.md")
        waitForText("Расширение файла изменится.")
        press(KeyEvent.KEYCODE_DPAD_UP)
        press(KeyEvent.KEYCODE_BUTTON_A, heldRepeat = true)
        waitForText("Новое имя: Sample.md")
        val renamed = File(source.parentFile, "Sample.md")
        assertEquals("synthetic", renamed.readText())
        assertFalse(source.exists())
        compose.waitUntil(5_000) { browser.state.value.first.status == ReadStatus.READY }
        val state = browser.state.value.first
        assertEquals("file:${renamed.canonicalPath}", state.cursorId)
        assertEquals(setOf(renamed.canonicalPath), state.selectedIds)
    }

    @Test
    fun gamepadBackCancelsNameEntryWithoutMovingOrTouchingFiles() {
        showBrowser()
        val cursor = browser.state.value.first.cursorId
        openContext()
        choose(ContextCommand.RENAME)
        compose.onNode(hasSetTextAction()).performTextReplacement("cancelled.txt")
        press(KeyEvent.KEYCODE_BUTTON_R1)
        press(KeyEvent.KEYCODE_BUTTON_B)
        // BACK dismisses an open IME before cancelling the name editor.
        if (compose.runOnIdle { browser.operations.dialog != null }) press(KeyEvent.KEYCODE_BUTTON_B)
        compose.runOnIdle {
            assertNull(browser.operations.dialog)
            assertEquals(PanelId.FIRST, browser.state.value.active)
            assertEquals(cursor, browser.state.value.first.cursorId)
        }
        assertTrue(source.exists())
        assertFalse(File(source.parentFile, "cancelled.txt").exists())
    }

    @Test
    fun renamingDirectoryRetargetsTheOtherPanelInsideIt() {
        showBrowser {
            val nested = File(source.parentFile, "Games/Save")
            check(nested.mkdirs())
            File(nested, "data.txt").writeText("content")
        }
        val root = BrowserLocation.Private(listOf(fixture.name, "source"))
        compose.runOnIdle { browser.navigate(PanelId.SECOND, root.copy(segments = root.segments + listOf("Games", "Save"))) }
        compose.waitUntil(5_000) { browser.state.value.second.files.any { it.name == "data.txt" } }
        compose.onNodeWithText("Games").performTouchInput { longClick() }
        choose(ContextCommand.RENAME)
        enterName("games")
        waitForText("Новое имя: games")
        compose.waitUntil(5_000) {
            browser.state.value.second.location == root.copy(segments = root.segments + listOf("games", "Save")) &&
                browser.state.value.second.files.any { it.name == "data.txt" }
        }
        assertEquals("content", File(source.parentFile, "games/Save/data.txt").readText())
    }

    @Test
    fun browserOpensReadOnlyContentUrisAndReportsAMissingViewer() {
        val launched = mutableListOf<Intent>()
        var reject = false
        showBrowser(launchExternal = {
            if (reject) throw ActivityNotFoundException()
            launched.add(it)
        })
        val before = browser.state.value
        press(KeyEvent.KEYCODE_BUTTON_A)
        compose.waitUntil(5_000) { launched.size == 1 }
        val view = compose.runOnIdle { launched.single() }
        assertEquals(Intent.ACTION_VIEW, view.action)
        assertEquals("content", view.data!!.scheme)
        assertEquals("text/plain", view.type)
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, view.flags)
        val resolver = compose.activity.contentResolver
        assertEquals("synthetic", resolver.openInputStream(view.data!!)?.bufferedReader()?.use { it.readText() })
        assertTrue(runCatching { resolver.openFileDescriptor(view.data!!, "rw")?.close() }.isFailure)

        openContext()
        choose(ContextCommand.OPEN_WITH)
        compose.waitUntil(5_000) { launched.size == 2 }
        val chooser = compose.runOnIdle { launched.last() }
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        val chosen = IntentCompat.getParcelableExtra(chooser, Intent.EXTRA_INTENT, Intent::class.java)
        assertEquals("content", chosen?.data?.scheme)
        assertEquals(before.active, browser.state.value.active)
        assertEquals(before.first.cursorId, browser.state.value.first.cursorId)
        assertEquals(before.second.location, browser.state.value.second.location)

        compose.runOnIdle { reject = true }
        compose.onNode(fileName(source.name)).performClick()
        waitForText("Нет подходящего приложения.")
        assertTrue(source.exists())
    }

    @Test
    fun restoreDialogFollowsAppLanguageWhileOpen() {
        val context = compose.activity.applicationContext
        val name = "sample.pcsettings"
        showBrowser {
            File(source.parentFile, name).writeBytes(SettingsStore(context).export(emptyList()))
        }
        fun verify(language: AppLanguage) {
            compose.runOnIdle { AppLanguageSettings.select(context, language) }
            val expected = context.createConfigurationContext(language.configuration(context.resources.configuration))
            for (id in listOf(R.string.settings_confirm, R.string.settings_replace, R.string.settings_restore)) {
                waitForText(expected.getString(id))
            }
            compose.onNodeWithText(expected.getString(R.string.pc_cancel), substring = true).assertExists()
        }
        repeat(2) { index ->
            compose.runOnIdle {
                val panel = browser.state.value.first
                val file = OperationSource(requireNotNull(panel.location), panel.files.single { it.name == name })
                browser.pickThemePath(settings = SettingsPath.IMPORT)
                browser.finishThemePicker(requireNotNull(browser.themePicker), OperationStorage(context), file)
            }
            compose.waitUntil(8_000) { browser.operations.pendingRestore != null }
            verify(AppLanguage.EN)
            verify(AppLanguage.RU)
            if (index == 0) press(KeyEvent.KEYCODE_BUTTON_B)
            else compose.onNodeWithText("Отмена", substring = true).performClick()
            compose.runOnIdle { assertTrue(browser.operations.pendingRestore == null) }
        }
    }

    private fun enterName(name: String) {
        compose.onNode(hasSetTextAction()).performTextReplacement(name)
        compose.onNodeWithText("Подтвердить").performClick()
    }

    private fun showBrowser(
        practice: BrowserPracticeMode? = null,
        sameDirectory: Boolean = false,
        windowHeight: Dp? = null,
        launchExternal: ((Intent) -> Unit)? = null,
        theme: ThemeMode? = null,
        populate: () -> Unit = {}
    ) {
        val activity = compose.activity
        val context = activity.applicationContext
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            AppLanguageSettings.initialize(context)
            previousLanguage = AppLanguageSettings.current
            AppLanguageSettings.select(context, AppLanguage.RU)
        }
        fixture = Files.createTempDirectory(context.filesDir.toPath(), "operation-test-").toFile()
        check(source.parentFile!!.mkdir())
        check(destination.parentFile!!.mkdir())
        source.writeText("synthetic")
        populate()
        val first = BrowserLocation.Private(listOf(fixture.name, "source"))
        val second = if (sameDirectory) first else BrowserLocation.Private(listOf(fixture.name, "destination"))
        val sourceCursor = "file:${source.canonicalPath}"
        compose.setContent {
            val scope = remember { CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) }
            val files = remember { FileSystemService(context) }
            val model = remember {
                BrowserViewModel(
                    readDirectory = { files.listPrivateDirectory((it as BrowserLocation.Private).segments) },
                    discoverVolumes = { emptyList() },
                    checkAccess = { SharedAccessStatus.LEGACY_UNAVAILABLE },
                    hasSafAccess = { false },
                    testScope = scope,
                    themeStore = ThemeStore { File(fixture, "themes") }
                )
            }
            val input = remember { AndroidInputAdapter(context) }
            DisposableEffect(input) {
                input.install(activity.window)
                if (practice != null) input.startPractice(null)
                onDispose {
                    input.dispose()
                    scope.cancel()
                }
            }
            LaunchedEffect(model) {
                browser = model
                model.navigate(PanelId.FIRST, first)
                model.setCursor(PanelId.FIRST, sourceCursor)
                model.state.first { it.first.location == first && it.first.status == ReadStatus.READY }
                model.navigate(PanelId.SECOND, second)
            }
            val modifier = if (windowHeight == null) Modifier else Modifier.height(windowHeight)
            val localized = remember {
                android.view.ContextThemeWrapper(activity, activity.theme).apply {
                    applyOverrideConfiguration(AppLanguage.RU.configuration(activity.resources.configuration))
                }
            }
            CompositionLocalProvider(
                LocalContext provides localized,
                LocalConfiguration provides localized.resources.configuration
            ) {
                val content: @Composable () -> Unit = {
                    FileManagerScreen(model, modifier = modifier, input = input, onExit = {},
                        practiceMode = practice, launchExternal = launchExternal)
                }
                if (theme == null) MaterialTheme(content = content)
                else PocketCommanderTheme(mode = theme, dynamicColor = false, content = content)
            }
        }
        waitForFile(source.name)
        // A quick operation only needs the hidden panel's destination, not a loaded listing.
        compose.waitUntil(8_000) {
            val panel = browser.state.value.second
            panel.location == second && (sameDirectory || panel.status == ReadStatus.READY)
        }
    }

    private fun openContext() = press(KeyEvent.KEYCODE_BUTTON_X)

    private fun openDestinationItem() {
        waitForFile(destination.name)
        compose.onNode(fileName(destination.name)).performTouchInput { longClick() }
    }

    private fun choose(command: ContextCommand) {
        if (command !in ContextMenuState.topCommands) {
            val text = requireNotNull(AppLanguageSettings.resources).getString(command.label)
            compose.waitUntil(8_000) {
                try {
                    compose.onNodeWithTag("file-context-commands").performScrollToNode(hasText(text))
                    true
                } catch (_: AssertionError) {
                    false
                }
            }
        }
        awaitCommand(command)
        compose.onNodeWithTag("context-row-${command.name}").performClick()
    }

    @Test
    fun menuCanReopenBeforeExitFinishesAndKeepsSingleActiveCursor() {
        showBrowser(windowHeight = 250.dp)
        openContext()
        awaitCommand(ContextCommand.MOVE)
        val viewport = compose.onNodeWithTag("file-context-commands")
        val first = compose.onNodeWithTag("context-row-CREATE_FOLDER")
        val archiver = requireNotNull(AppLanguageSettings.resources).getString(ContextCommand.ARCHIVER.label)
        viewport.performScrollToNode(hasText(archiver))
        compose.mainClock.autoAdvance = false
        try {
            compose.mainClock.advanceTimeBy(150)
            press(KeyEvent.KEYCODE_BUTTON_B)
            compose.mainClock.advanceTimeByFrame()
            compose.onNodeWithTag("file-context-menu").assertDoesNotExist()
            openContext()
            compose.mainClock.advanceTimeByFrame()
            compose.onNodeWithTag("file-context-menu").assertExists()
            compose.onNodeWithTag("context-row-COPY").assertIsSelected()
            press(KeyEvent.KEYCODE_DPAD_LEFT)
            compose.mainClock.advanceTimeByFrame()
            compose.onNodeWithTag("context-row-PROPERTIES").assertIsSelected()
        } finally {
            compose.mainClock.autoAdvance = true
        }
        awaitCommand(ContextCommand.MOVE)
        val top = viewport.getUnclippedBoundsInRoot().top
        assertEquals(top, first.getUnclippedBoundsInRoot().top)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        first.assertIsSelected()
        assertEquals(top, first.getUnclippedBoundsInRoot().top)
    }

    @Test
    fun toolbarHintWaitsForDwellAndClearsOnNavigation() {
        showBrowser()
        openContext()
        compose.mainClock.autoAdvance = false
        try {
            compose.mainClock.advanceTimeBy(2_900)
            compose.onNodeWithTag("context-tooltip").assertDoesNotExist()
            compose.mainClock.advanceTimeBy(200)
            compose.onNodeWithTag("context-tooltip").assertExists()
            press(KeyEvent.KEYCODE_DPAD_RIGHT)
            compose.mainClock.advanceTimeByFrame()
            compose.onNodeWithTag("context-tooltip").assertDoesNotExist()
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    private fun awaitCommand(command: ContextCommand) {
        compose.waitUntil(8_000) {
            compose.onAllNodesWithTag("context-row-${command.name}").fetchSemanticsNodes()
                .any { !it.config.contains(SemanticsProperties.Disabled) }
        }
    }

    private fun focusContextIcon(command: ContextCommand) {
        awaitCommand(command)
        val node = compose.onNodeWithTag("context-row-${command.name}")
        repeat(ContextCommand.entries.size) {
            if (node.fetchSemanticsNode().config[SemanticsProperties.Selected]) return
            val onTop = ContextMenuState.topCommands.any { icon ->
                compose.onNodeWithTag("context-row-${icon.name}").fetchSemanticsNode()
                    .config[SemanticsProperties.Selected]
            }
            press(if (onTop) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_UP)
        }
        node.assertIsSelected()
    }

    private fun awaitSuccess(count: Int = 1, previous: FileOperationNotice? = null) {
        val text = "Успешно: $count из $count"
        var observed: FileOperationNotice? = null
        compose.waitUntil(8_000) {
            observed = browser.operations.notice?.takeUnless { it === previous }
            observed != null
        }
        val result = requireNotNull(observed)
        assertEquals(result.lines.joinToString("\n"), text, result.lines.first())
        waitForText(text)
    }

    private fun waitForText(text: String) {
        compose.waitUntil(8_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun fileName(name: String) =
        hasText(name.substringBeforeLast('.')) and hasText("." + name.substringAfterLast('.'))

    private fun waitForFile(name: String) {
        compose.waitUntil(8_000) { compose.onAllNodes(fileName(name)).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun press(code: Int, heldRepeat: Boolean = false) {
        compose.runOnIdle {
            val now = SystemClock.uptimeMillis()
            assertTrue("Gamepad key ${KeyEvent.keyCodeToString(code)} was not routed", dispatchKey(code, KeyEvent.ACTION_DOWN, now))
            if (heldRepeat) assertTrue(dispatchKey(code, KeyEvent.ACTION_DOWN, now, repeat = 1))
            dispatchKey(code, KeyEvent.ACTION_UP, now)
        }
    }

    private fun pressChord(modifier: Int, button: Int) {
        compose.runOnIdle {
            val now = SystemClock.uptimeMillis()
            assertTrue(dispatchKey(modifier, KeyEvent.ACTION_DOWN, now))
            assertTrue(dispatchKey(button, KeyEvent.ACTION_DOWN, now))
            assertTrue(dispatchKey(button, KeyEvent.ACTION_DOWN, now, repeat = 1))
            dispatchKey(button, KeyEvent.ACTION_UP, now)
            dispatchKey(modifier, KeyEvent.ACTION_UP, now)
        }
    }

    private fun dispatchKey(code: Int, action: Int, start: Long, repeat: Int = 0): Boolean =
        compose.activity.window.callback.dispatchKeyEvent(
            KeyEvent(start, SystemClock.uptimeMillis(), action, code, repeat, 0,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_GAMEPAD)
        )
}
