package com.famicombro.pocketcommander.ui

import com.famicombro.pocketcommander.input.*
import com.famicombro.pocketcommander.ui.theme.*
import java.io.InputStream
import java.net.URI
import java.nio.ByteBuffer
import java.util.Base64

internal typealias BackupFields = Map<String, Any?>
internal data class SettingsSnapshot(val groups: Map<String, BackupFields>, val themes: List<SavedTheme>)
internal class UnsupportedSettings : IllegalArgumentException()

private fun Any?.obj(): BackupFields {
    require(this is Map<*, *> && keys.all { it is String })
    @Suppress("UNCHECKED_CAST")
    return this as BackupFields
}

private fun Any?.array() = this as List<*>
private fun Any?.text() = (this as String).also {
    require(it.isNotBlank() && it.length <= 8192 && it.none { c -> c == '\u0000' })
}
private fun Any?.int() = Math.toIntExact(this as Long)
private fun BackupFields.only(vararg names: String) = require(keys.all { it in names })

// JSON output for the closed set of strings, integers, booleans, maps and lists in v1.
private fun StringBuilder.json(v: Any?, indent: String = "") {
    when (v) {
        null, is Boolean, is Long, is Int -> append(v)
        is String -> {
            append('"')
            for (c in v) when (c) {
                '"', '\\' -> append('\\').append(c)
                else -> if (c < ' ') append("\\u").append(c.code.toString(16).padStart(4, '0')) else append(c)
            }
            append('"')
        }
        is Map<*, *>, is List<*> -> {
            val obj = v is Map<*, *>
            append(if (obj) '{' else '[')
            val children = if (v is Map<*, *>) v.entries else v as List<*>
            val deeper = indent + "  "
            children.forEachIndexed { index, item ->
                if (index > 0) append(',')
                append('\n').append(deeper)
                if (item is Map.Entry<*, *>) {
                    json(item.key)
                    append(": ")
                    json(item.value, deeper)
                } else json(item, deeper)
                require(length <= SettingsDocument.LIMIT)
            }
            if (children.isNotEmpty()) append('\n').append(indent)
            append(if (obj) '}' else ']')
        }
        else -> throw IllegalArgumentException()
    }
}

private fun stringify(value: Any?) = buildString { json(value) }

internal object SettingsDocument {
    const val LIMIT = 4 * 1024 * 1024
    private const val FORMAT = "PocketCommander.settings"
    private val id = Regex("[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}")
    private val startupKeys = setOf("destination", "toolbar_labels", "verify_extracted_files",
        "show_hidden_files", "show_dates", "font_percent", "single_motion", "dual_motion",
        "theme_mode", "imported_theme_id", "rounded_active_panel", "panel_corner_radius")
    val keys = mapOf(
        "browser_startup" to startupKeys + setOf("panel_1", "panel_2"),
        "browser_sort" to setOf("panel_1", "panel_2"),
        "favorite_folders" to setOf("entries_v1"),
        "controller_bindings" to setOf("layout"),
        "interface" to setOf("language")
    )

    // Expose readable path components instead of the internal Base64 storage encoding.
    private fun folders(encoded: String): List<List<String>> {
        if (encoded.isEmpty()) return emptyList()
        return encoded.lines().map { row -> row.split('\t').map {
            Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(Base64.getDecoder().decode(it))).toString()
        } }
    }

    private fun encodeFolders(v: Any?, limit: Int): String {
        val rows = v.array()
        require(rows.size <= limit)
        val encoded = rows.joinToString("\n") { row ->
            val fields = row.array().map { it.text() }
            require(fields.size in 2..1028)
            when (fields[0]) {
                "private", "shared" -> {
                    val offset = if (fields[0] == "private") 2 else 3
                    require(fields.size >= offset)
                    for (part in fields.drop(2)) require(part != "." && part != ".." && '/' !in part && '\\' !in part)
                }
                "saf" -> {
                    require(fields.size >= 4 && fields.size % 2 == 0)
                    val uri = URI(fields[2])
                    require(uri.scheme == "content" && uri.authority != null && uri.userInfo == null &&
                        uri.rawPath.startsWith("/tree/") && uri.query == null && uri.fragment == null)
                }
                else -> throw IllegalArgumentException()
            }
            fields.joinToString("\t") { Base64.getEncoder().encodeToString(it.toByteArray()) }
        }
        val entries = FavoriteCodec.decode(encoded)
        require(entries.size == rows.size && entries.distinctBy { it.target.identity() }.size == entries.size)
        return encoded
    }

    fun encode(snapshot: SettingsSnapshot, version: String): ByteArray {
        val prefs = snapshot.groups
        val startup = prefs["browser_startup"].orEmpty()
        val document = linkedMapOf<String, Any?>(
            "format" to FORMAT, "version" to 1, "appVersion" to version,
            "preferences" to startup.filterKeys { it in startupKeys },
            "language" to prefs["interface"].orEmpty().filterKeys { it == "language" },
            "panels" to listOf("panel_1", "panel_2").associateWith { key ->
                buildMap<String, Any> {
                    (startup[key] as? String)?.let { put("lastDirectory", folders(it)) }
                    (prefs["browser_sort"]?.get(key) as? String)?.let {
                        val sort = PanelSort.decode(it)
                        put("sort", sort.key.name)
                        put("ascending", sort.ascending)
                        put("foldersFirst", sort.foldersFirst)
                        put("grouping", sort.grouping.name)
                    }
                }
            },
            "favorites" to folders(prefs["favorite_folders"]?.get("entries_v1") as? String ?: ""),
            "controllers" to (prefs["controller_bindings"]?.get("layout") as? String)?.let {
                ThemeJson(it, settings = true).read()
            }.orEmpty(),
            "themes" to snapshot.themes.associate { it.id to ThemeJson(ThemeFile.encode(it.palette)).read() }
        )
        return stringify(document).toByteArray().also { require(it.size <= LIMIT) }
    }

    fun read(input: InputStream): SettingsSnapshot {
        val buf = ByteArray(LIMIT + 1)
        var used = 0
        while (used < buf.size) {
            val n = input.read(buf, used, buf.size - used)
            if (n < 0) break
            require(n > 0)
            used += n
        }
        require(used <= LIMIT)
        val text = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(buf, 0, used)).toString()
        val root = ThemeJson(text.removePrefix("\uFEFF"), settings = true).read()
        require(root["format"] == FORMAT)
        if (root["version"] != 1L) throw UnsupportedSettings()
        root.only("format", "version", "appVersion", "preferences", "language", "panels", "favorites", "controllers", "themes")
        require(root["appVersion"].text().length <= 64 && root.size > 3)
        fun section(name: String) = if (name in root) root[name].obj() else emptyMap()
        val themes = section("themes").map { (key, value) ->
            require(id.matches(key))
            val palette = ThemeFile.read(stringify(value.obj()).byteInputStream())
            require(ThemeJson(ThemeFile.encode(palette)).read() == value)
            SavedTheme(key, palette)
        }
        require(themes.distinctBy { it.palette.name }.size == themes.size)
        val startup = section("preferences").mapValues { (key, v) ->
            require(key in startupKeys)
            when (key) {
                "destination" -> StartupDestination.valueOf(v.text()).name
                "theme_mode" -> ThemeMode.valueOf(v.text()).name
                "single_motion" -> SingleMotion.valueOf(v.text()).name
                "dual_motion" -> DualMotion.valueOf(v.text()).name
                "font_percent" -> v.int().also { n -> require(FontSizeOption.entries.any { it.percent == n }) }
                "panel_corner_radius" -> v.int().also { require(it in 0..MAX_PANEL_RADIUS) }
                "imported_theme_id" -> v.text().also { selected -> require(themes.any { it.id == selected }) }
                else -> v as Boolean
            }
        }.toMutableMap()
        // Old installations may still have the pre-migration copies in browser_launch.
        startup.putIfAbsent("toolbar_labels", false)
        startup.putIfAbsent("verify_extracted_files", true)
        val sorts = section("panels").mapValues { (key, raw) ->
            require(key == "panel_1" || key == "panel_2")
            val panel = raw.obj()
            panel.only("lastDirectory", "sort", "ascending", "foldersFirst", "grouping")
            if ("lastDirectory" in panel) startup[key] = encodeFolders(panel["lastDirectory"], 1)
            PanelSort(SortKey.valueOf(panel.getOrDefault("sort", "NAME").text()),
                panel.getOrDefault("ascending", true) as Boolean, panel.getOrDefault("foldersFirst", true) as Boolean,
                FileGrouping.valueOf(panel.getOrDefault("grouping", "TYPE").text())).encode()
        }
        val language = section("language")
        language.only("language")
        if ("language" in language) require(language["language"] in listOf("en", "ru"))
        val favorites = encodeFolders(root.getOrDefault("favorites", emptyList<Any>()), 4096)
        val controls = section("controllers")
        val bindings = if (controls.isEmpty()) emptyMap() else {
            validateControls(controls)
            mapOf("layout" to stringify(controls))
        }
        return SettingsSnapshot(mapOf("browser_startup" to startup, "browser_sort" to sorts,
            "interface" to language, "favorite_folders" to mapOf("entries_v1" to favorites),
            "controller_bindings" to bindings), themes)
    }

    private fun validateControls(layout: BackupFields) {
        layout.only("version", "profiles")
        require(layout["version"] == 3L)
        val seen = mutableSetOf<ControllerProfile>()
        for (raw in layout["profiles"].array()) {
            val p = raw.obj()
            p.only("descriptor", "vendor", "product", "actions", "hotkeys")
            val profile = ControllerProfile(p["descriptor"].text(), p["vendor"].int(), p["product"].int())
            require(profile.vendor >= 0 && profile.product >= 0 && seen.add(profile))
            val actions = p["actions"].obj().mapKeys { InputAction.valueOf(it.key) }.mapValues { (_, value) ->
                if (value == null) null else {
                    val b = value.obj()
                    b.only("source", "key", "scan", "axis", "direction")
                    val binding = InputBinding(b["source"].int(), b["key"].int(), b["scan"].int(),
                        b["axis"].int(), b["direction"].int())
                    require(binding.axis == -1 && binding.direction == 0 && isBindableKey(binding.key) ||
                        binding.axis in supportedAxes && binding.key == 0 && binding.direction in setOf(-1, 1))
                    binding
                }
            }
            val assigned = actions.values.filterNotNull()
            require(assigned.indices.none { i -> assigned.take(i).any {
                it.matchesAssignment(assigned[i]) || assigned[i].matchesAssignment(it)
            } })
            val check = InputLayout(mapOf(profile to actions))
            require(check.missingRequired(profile, false).isEmpty() || check.missingRequired(profile, true).isEmpty())
            val chords = p["hotkeys"].obj().mapValues { it.value?.text() }
            require(encodeHotkeys(decodeHotkeys(chords)) == chords)
        }
    }
}
