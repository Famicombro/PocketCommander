package com.famicombro.pocketcommander

import com.famicombro.pocketcommander.ui.PanelId
import com.famicombro.pocketcommander.ui.panelHeading
import com.famicombro.pocketcommander.ui.shortName
import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.*
import org.junit.Test
import org.w3c.dom.Element

class AppLanguageTest {
    @Test fun offlineProjectLicenseMatchesRepositoryInBothLanguages() {
        val license = File("../LICENSE").readLines()
        assertTrue("Copyright (c) 2026 Famicombro" in license)
        assertEquals(license, File("src/main/assets/pocket-commander-LICENSE.txt").readLines())
        for (folder in listOf("values", "values-ru")) {
            val strings = read(folder)
            val title = strings.getValue("project_license")
            assertTrue(title.contains("Pocket Commander") && title.contains("MIT"))
            assertTrue(strings.getValue("project_author").contains("Famicombro"))
        }
    }

    @Test fun firstChoiceIsPersistedAndOnlyAChangeWritesAgain() {
        val saved = mutableListOf<String>()
        fun launch(system: String) = LanguageSelection(saved.lastOrNull(), system) { saved.add(it) }
        val first = launch("ru")
        assertEquals(listOf("ru"), saved)
        assertEquals(AppLanguage.RU, launch("fr").current)
        first.select(AppLanguage.EN)
        first.select(AppLanguage.EN)
        assertEquals(AppLanguage.EN, first.current)
        assertEquals(AppLanguage.EN, launch("ru").current)
        assertEquals(listOf("ru", "en"), saved)
    }

    @Test fun workerErrorsResolveCodesArgumentsAndPipeFailuresInBothLanguages() {
        for (folder in listOf("values", "values-ru")) {
            val strings = read(folder)
            val fallback = strings.getValue("pc_file_system_error")
            fun decode(message: String) = decodeWorkerError(message, fallback) { id, args ->
                val key = R.string::class.java.fields.single { it.getInt(null) == id }.name
                strings.getValue(key).format(*args)
            }
            val group = "@pc:${R.string.pc_group_gid}"
            val blocked = "@pc:${R.string.pc_replacement_blocked_attribute_mismatch}:$group"
            assertEquals(strings.getValue("pc_replacement_blocked_attribute_mismatch")
                .format(strings.getValue("pc_group_gid")), decode(blocked))
            assertEquals(strings.getValue("pc_system_denied_access_errno").format(13),
                decode("@pc:${R.string.pc_system_denied_access_errno}:13"))
            assertEquals(strings.getValue("pc_read_error"), decode("Remote error: @pc:${R.string.pc_read_error}"))
            assertEquals(fallback, decode("@pc:invalid"))
            assertEquals(fallback, decode("Remote error: @pc:"))
            assertEquals(fallback, decode("@pc:0"))
            assertEquals("sample@pc:42", decode("sample@pc:42"))
            assertEquals("sample: @pc:42", decode("sample: @pc:42"))
        }
    }

    @Test fun firstRunUsesPrimaryLanguageAndSavedChoiceWinsOnRestart() {
        for (tag in listOf("ru", "ru-RU", "ru-KZ", "en-US", "fr", "ja-JP", "ar")) {
            val system = Locale.forLanguageTag(tag).language
            val detected = AppLanguage.resolve(null, system)
            assertEquals(if (tag.startsWith("ru")) AppLanguage.RU else AppLanguage.EN, detected)
            for (choice in AppLanguage.entries) assertEquals(choice, AppLanguage.resolve(choice.tag, system))
        }
    }

    private fun read(folder: String): Map<String, String> {
        val file = File("src/main/res/$folder/strings.xml")
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = doc.getElementsByTagName("*")
        val values = mutableMapOf<String, String>()
        val arrayIndices = mutableMapOf<Element, Int>()
        for (index in 0 until nodes.length) {
            val node = nodes.item(index) as Element
            val key = when (node.tagName) {
                "string" -> node.getAttribute("name")
                "item" -> {
                    val parent = node.parentNode as Element
                    if (parent.getAttribute("translatable") == "false") continue
                    val suffix = when (parent.tagName) {
                        "plurals" -> node.getAttribute("quantity")
                        "string-array" -> arrayIndices.merge(parent, 1, Int::plus).toString()
                        else -> continue
                    }
                    parent.getAttribute("name") + "/" + suffix
                }
                else -> continue
            }
            assertTrue(key, node.textContent.isNotBlank())
            assertNull(key, values.put(key, node.textContent))
        }
        return values
    }

    @Test fun panelNamesAndTitleColorsAreFixedInBothLanguages() {
        for (folder in listOf("values", "values-ru")) {
            val strings = read(folder)
            val ru = folder == "values-ru"
            for (panel in PanelId.entries) {
                val first = panel == PanelId.FIRST
                val code = if (first) "L1" else "R1"
                assertEquals(if (first) R.string.panel_blue else R.string.panel_red, panel.shortName)
                assertEquals(code, strings.getValue(if (first) "panel_blue" else "panel_red"))
                assertEquals(if (ru) "Панель $code" else "Panel $code", strings.getValue("browser_panel_name").format(code))
                assertEquals(if (ru) "Активировать панель $code" else "Activate panel $code",
                    strings.getValue(if (first) "input_panel_one" else "input_panel_two"))
                for (key in listOf("browser_display", "browser_display_sort", "browser_display_group")) {
                    val title = strings.getValue(key)
                    val heading = panelHeading(strings.getValue("panel_menu_title").format(title, code), code, panel)
                    assertEquals("$title ($code)", heading.text)
                    val span = heading.spanStyles.single()
                    assertEquals(code, heading.text.substring(span.start, span.end))
                    assertEquals(androidx.compose.ui.graphics.Color(if (first) 0xFF2979D1 else 0xFFD7474D), span.item.color)
                }
            }
        }
    }

    @Test fun translationsAndFormatArgumentsMatch() {
        val english = read("values")
        val russian = read("values-ru")
        assertEquals(english.keys, russian.keys)
        val placeholder = Regex("%(?:[0-9]+[$])?(?:[.][0-9]+)?[dsf]")
        fun arguments(value: String) = placeholder.findAll(value).map { it.value }.sorted().toList()
        val originalNames = mapOf(
            "unrar_license" to "UnRAR 7.30",
            "family_solarized" to "Solarized",
            "family_gruvbox" to "Gruvbox",
            "family_catppuccin" to "Catppuccin",
            "family_tokyo" to "Tokyo Night",
            "family_everforest" to "Everforest",
            "family_one" to "One",
            "family_dracula" to "Dracula",
            "family_nord" to "Nord",
            "project_themes" to "PZDT Themes · DMG-01",
            "theme_dmg_01" to "DMG-01",
            "theme_pzdt_light" to "PZDT Light",
            "theme_pzdt_dark" to "PZDT Dark",
            "theme_solarized_light" to "Solarized Light",
            "theme_solarized_dark" to "Solarized Dark",
            "theme_gruvbox_light" to "Gruvbox Light",
            "theme_gruvbox_dark" to "Gruvbox Dark",
            "theme_catppuccin_latte" to "Catppuccin Latte",
            "theme_catppuccin_mocha" to "Catppuccin Mocha",
            "theme_tokyo_night_day" to "Tokyo Night Day",
            "theme_tokyo_night_storm" to "Tokyo Night Storm",
            "theme_everforest_light" to "Everforest Light",
            "theme_everforest_dark" to "Everforest Dark",
            "theme_one_light" to "One Light",
            "theme_one_dark" to "One Dark"
        )
        for ((key, name) in originalNames) {
            assertEquals(key, name, english[key])
            assertEquals(key, name, russian[key])
        }
        english.forEach { (key, value) ->
            assertEquals(key, arguments(value), arguments(russian.getValue(key)))
            if (value == russian[key] && value.any { it.isLetter() }) {
                assertTrue(key, key in originalNames || key in setOf("root_data", "root_user", "adb_data", "adb_obb", "browser_saf_advanced",
                    "app_name", "shizuku_title", "language_ru", "language_en", "root_title", "panel_blue", "panel_red") ||
                    placeholder.replace(value, "").none { it.isLetter() })
            }
            if (key != "language_ru") assertFalse(key, Regex("[А-Яа-яЁё]").containsMatchIn(value))
        }
        for (strings in listOf(english, russian)) {
            assertEquals("Русский", strings["language_ru"])
            assertEquals("English", strings["language_en"])
        }
    }
}
