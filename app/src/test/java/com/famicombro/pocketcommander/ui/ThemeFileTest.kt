package com.famicombro.pocketcommander.ui

import androidx.compose.ui.graphics.Color
import com.famicombro.pocketcommander.ui.theme.*
import org.junit.Assert.*
import org.junit.Test

class ThemeFileTest {
    private fun read(json: String) = ThemeFile.read(json.byteInputStream())

    @Test fun allBuiltInRolesRoundTrip() {
        for (mode in ThemeMode.entries) {
            val dark = mode.isDark(false)
            val palette = mode.customPalette()
            val scheme = palette?.first ?: if (dark) DarkColorScheme else LightColorScheme
            val original = ImportedTheme(mode.name, dark, scheme, palette?.second ?: PocketColors.from(scheme))
            val json = ThemeFile.encode(original)
            assertEquals(61, Regex("#[0-9A-F]{8}").findAll(json).count())
            assertEquals(json, ThemeFile.encode(read(json)))
            assertEquals(original.pocket, read(json).pocket)
        }
    }

    @Test fun partialPaletteInheritsAndKeepsNameAndExtensionIndependent() {
        val theme = read("""{"version":1,"name":"Моя \"A\"","dark":true,"radius":2,
            "future":[{"field":null},1.2e-2],"colors":{"fileName":"#834422","extension":"#8300BEEF",
            "future":{"name":false},"firstPanel":"#00000000"}}""")
        assertEquals("Моя \"A\"", theme.name)
        assertEquals(DarkColorScheme.surface, theme.scheme.surface)
        assertEquals(PocketColors.from(DarkColorScheme).cursor, theme.pocket.cursor)
        assertEquals(Color(0xFF834422), theme.pocket.fileName)
        assertEquals(Color(0x8300BEEF), theme.pocket.extension)
        assertEquals(Color.Transparent, theme.pocket.firstPanel)
        val encoded = ThemeFile.encode(theme)
        assertFalse(encoded.contains("radius"))
        assertEquals(theme.pocket, read(encoded).pocket)
        assertEquals(LightColorScheme.surface, read("""{"version":1,"name":"A","colors":{}}""").scheme.surface)
    }

    @Test fun rejectsBrokenOrUnsupportedDocuments() {
        val ok = """{"version":1,"name":"A","colors":{"primary":"#012345"}}"""
        for (bad in listOf(ok.dropLast(1), ok + "!", ok.replace(":1", ":2"), ok.replace(":1", ":true"),
            ok.replace("012345", "1234"), ok.replace("012345", "00gg00"), ok.replace("\"#012345\"", "null"),
            ok.replace("\"A\"", "\" \""), ok.replace("\"A\"", "\"\\uD800\""), ok.replace("}}", ",}}"),
            ok.replace("\"A\"", "\"A\",\"name\":\"B\""), " ".repeat(65537) + ok,
            ok.replace("\"#012345\"", "[".repeat(10000)))) {
            assertThrows(IllegalArgumentException::class.java) { read(bad) }
        }
        assertThrows(java.nio.charset.CharacterCodingException::class.java) {
            ThemeFile.read(byteArrayOf(0xC0.toByte(), 0x80.toByte()).inputStream())
        }
    }
}
