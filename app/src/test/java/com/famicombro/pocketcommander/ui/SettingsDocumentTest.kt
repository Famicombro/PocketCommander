package com.famicombro.pocketcommander.ui

import com.famicombro.pocketcommander.input.InputAction
import com.famicombro.pocketcommander.ui.theme.*
import com.famicombro.pocketcommander.model.FileItem
import com.famicombro.pocketcommander.model.LocalResource
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

class SettingsDocumentTest {
    @get:Rule val folder = TemporaryFolder()
    private val id = "21b31b8e-1b30-4202-b9b7-03fcd6c18287"
    private val palette = ThemeFile.read("""{"version":1,"name":"Mint","dark":true,"colors":{"extension":"#AA88FF"}}""".byteInputStream())
    private val controls = """{"version":3,"profiles":[{"descriptor":"offline","vendor":4,"product":7,
        "actions":{"SELECT":{"source":0,"key":100,"scan":0,"axis":-1,"direction":0}},
        "hotkeys":{"L2_UP":"REFRESH","R2_A":null}}]}"""
    private val favorites = FavoriteCodec.encode(listOf(
        FavoriteFolder("Карты", FavoriteTarget.Shared("offline", listOf("Maps"))),
        FavoriteFolder("Tree", FavoriteTarget.Saf("content://example/tree/test", "test", listOf(SafFolder("2","Sub"))))
    ))
    private fun sample() = SettingsSnapshot(mapOf(
        "browser_startup" to mapOf("font_percent" to 120, "single_motion" to "FADE",
            "dual_motion" to "PULSE", "panel_corner_radius" to 8, "toolbar_labels" to false,
            "verify_extracted_files" to true, "imported_theme_id" to id, "show_dates" to false),
        "browser_sort" to mapOf("panel_1" to "NAME,true,true,TYPE", "panel_2" to "SIZE,false,false,DATE"),
        "interface" to mapOf("language" to "ru"),
        "favorite_folders" to mapOf("entries_v1" to favorites),
        "controller_bindings" to mapOf("layout" to controls)
    ), listOf(SavedTheme(id, palette)))

    private fun encoded(snapshot: SettingsSnapshot = sample()) = SettingsDocument.encode(snapshot, "0.20.31").decodeToString()
    private fun read(text: String) = SettingsDocument.read(text.byteInputStream())

    @Test fun roundTripAllGroupsAndTheme() {
        val result = read(encoded())
        assertEquals(sample().groups - "controller_bindings", result.groups - "controller_bindings")
        assertEquals(ThemeJson(controls, true).read(), ThemeJson(result.groups.getValue("controller_bindings")["layout"] as String, true).read())
        assertEquals(id, result.themes.single().id)
        assertEquals(ThemeFile.encode(palette), ThemeFile.encode(result.themes.single().palette))
        assertEquals(encoded(), encoded(result))
    }

    @Test fun invalidSettingsAndIncompatibleVersionsNeverReachRestore() {
        val text = encoded()
        for (invalid in listOf(text.dropLast(4), text.replace("PocketCommander.settings", "foreign"),
            text.replace("\"font_percent\": 120", "\"font_percent\": \"120\""),
            text.replace("\"panel_corner_radius\": 8", "\"panel_corner_radius\": 99"),
            text.replace("L2_UP", "L2_BAD"), text.replace("REFRESH", "INVALID"),
            text.replace("\"key\": 100", "\"key\": 0"), text.replace("\"SELECT\": {", "\"OPEN\": null, \"SELECT\": {"),
            text.replace("#FFAA88FF", "#XXAA88FF"), text.replaceFirst(id, "other"),
            text.replace("\"language\": \"ru\"", "\"language\": \"ru\", \"language\": \"en\""))) {
            assertNotEquals(text, invalid)
            assertThrows(Exception::class.java) { read(invalid) }
        }
        assertThrows(UnsupportedSettings::class.java) { read(text.replaceFirst("\"version\": 1", "\"version\": 2")) }
        assertThrows(IllegalArgumentException::class.java) { read(" ".repeat(SettingsDocument.LIMIT+1)) }
    }

    @Test fun allowlistAndMissingDefaults() {
        val secret = "forbidden-marker"
        val snapshot = SettingsSnapshot(mapOf("browser_startup" to mapOf("password" to secret),
            "saf_prefs" to mapOf("grant" to secret), "browser_launch" to mapOf("session" to secret),
            "interface" to mapOf("root" to secret)), emptyList())
        val text = encoded(snapshot)
        assertFalse(text.contains(secret))
        val data = read(text)
        assertTrue(data.themes.isEmpty())
        assertEquals(listOf("panel_1", "panel_2").associateWith { PanelSort(grouping = FileGrouping.TYPE).encode() },
            data.groups.getValue("browser_sort"))
        assertFalse(data.groups.getValue("browser_startup").containsKey("theme_mode"))
    }

    @Test fun cancellationAndFailureKeepOldPreferencesAndTheme() {
        val parent = folder.root
        val oldFile = parent.resolve("themes").apply { mkdir() }.resolve("old")
        oldFile.writeText("previous")
        val data = read(encoded())
        val old = data.groups.mapValues { mapOf("old" to true) as BackupFields }
        val state = old.toMutableMap()
        fun restore() = replaceSettings(parent, data, old) { name, fields ->
            state[name] = fields
            if (name == "interface" && fields != old[name]) throw IOException()
        }
        var cancelled = 0
        for (action in listOf(InputAction.BACK, InputAction.OPEN)) {
            handleConfirmationAction(action, false, {}, ::restore, { cancelled++ })
        }
        assertEquals(2, cancelled)
        assertEquals(old, state)
        assertThrows(IOException::class.java) { restore() }
        assertEquals(old, state)
        assertEquals("previous", oldFile.readText())
        replaceSettings(parent, data, old) { name, fields -> state[name] = fields }
        assertFalse(oldFile.exists())
        assertEquals(ThemeFile.encode(palette), parent.resolve("themes/$id").readText())
        assertEquals(data.groups, state)
    }

    @Test fun pickerAndExtension() {
        val picker = ThemePicker(settings = SettingsPath.IMPORT)
        fun accepts(name: String) = picker.accepts(FileItem(LocalResource(name, name, false, null, null, null)))
        assertTrue(accepts("a.PCSETTINGS"))
        assertFalse(accepts("a.pctheme"))
        assertEquals("a.pcsettings", documentName("a", SETTINGS_SUFFIX))
        assertEquals("a.pcsettings", documentName("a.pcsettings", SETTINGS_SUFFIX))
        assertThrows(IOException::class.java) { documentName("../file", SETTINGS_SUFFIX) }
    }
}
