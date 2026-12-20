package com.famicombro.pocketcommander.ui

import android.content.Context
import androidx.core.content.edit
import com.famicombro.pocketcommander.ui.theme.ThemeMode

internal enum class StartupDestination { HOME, LAST_DIRECTORIES }

internal interface BrowserStartup : BrowserLaunchSettings {
    var destination: StartupDestination
    var showHiddenFiles: Boolean
        get() = false
        set(_) {}
    var showDates: Boolean
        get() = false
        set(_) {}
    var importedThemeId: String?
        get() = null
        set(_) {}
    var fontSizeOption: FontSizeOption
        get() = FontSizeOption.DEFAULT
        set(_) {}
    var panelMotion: PanelMotion
        get() = PanelMotion()
        set(_) {}
    var themeMode: ThemeMode
        get() = ThemeMode.SYSTEM
        set(_) {}
    var panelAppearance: PanelAppearance
        get() = PanelAppearance()
        set(_) {}
    fun lastDirectory(panel: PanelId): FavoriteTarget?
    fun rememberDirectory(panel: PanelId, target: FavoriteTarget)
}

internal interface BrowserLaunchSettings {
    var showIconLabels: Boolean
        get() = false
        set(_) {}
    var verifyExtractedFiles: Boolean
        get() = true
        set(_) {}
    fun markFirstAccessCheck(): Boolean = false
}

internal class BrowserStartupPreferences(context: Context) : BrowserStartup {
    private val preferences = context.applicationContext.getSharedPreferences("browser_startup", Context.MODE_PRIVATE)

    private val launchPreferences = context.applicationContext.getSharedPreferences("browser_launch", Context.MODE_PRIVATE)

    init {
        val legacyOptions = listOf("toolbar_labels", "verify_extracted_files").filter {
            !preferences.contains(it) && launchPreferences.contains(it)
        }
        if (legacyOptions.isNotEmpty()) preferences.edit {
            legacyOptions.forEach { putBoolean(it, launchPreferences.getBoolean(it, false)) }
        }
    }

    override var showIconLabels: Boolean
        get() = preferences.getBoolean("toolbar_labels", false)
        set(value) { preferences.edit { putBoolean("toolbar_labels", value) } }

    override var verifyExtractedFiles: Boolean
        get() = preferences.getBoolean("verify_extracted_files", true)
        set(value) { preferences.edit { putBoolean("verify_extracted_files", value) } }

    override fun markFirstAccessCheck(): Boolean {
        if (launchPreferences.getBoolean("first_access_checked", false)) return false
        launchPreferences.edit { putBoolean("first_access_checked", true) }
        return true
    }

    override var destination: StartupDestination
        get() = StartupDestination.entries.firstOrNull { it.name == preferences.getString("destination", null) }
            ?: StartupDestination.HOME
        set(value) { preferences.edit { putString("destination", value.name) } }

    override var showHiddenFiles: Boolean
        get() = preferences.getBoolean("show_hidden_files", false)
        set(value) { preferences.edit { putBoolean("show_hidden_files", value) } }

    override var showDates: Boolean
        get() = preferences.getBoolean("show_dates", true)
        set(value) { preferences.edit { putBoolean("show_dates", value) } }

    override var importedThemeId: String?
        get() = preferences.getString("imported_theme_id", null)
        set(value) { preferences.edit { putString("imported_theme_id", value) } }

    override var fontSizeOption: FontSizeOption
        get() = FontSizeOption.restore(preferences.getInt("font_percent", FontSizeOption.DEFAULT.percent))
        set(value) { preferences.edit { putInt("font_percent", value.percent) } }

    override var panelMotion: PanelMotion
        get() = PanelMotion.restore(
            preferences.getString("single_motion", SingleMotion.PUSH.name),
            preferences.getString("dual_motion", DualMotion.BREATHING.name)
        )
        set(value) {
            preferences.edit {
                putString("single_motion", value.single.name)
                putString("dual_motion", value.dual.name)
            }
        }

    override var themeMode: ThemeMode
        get() = preferences.getString("theme_mode", ThemeMode.PZDT_DARK.name).let { saved ->
            ThemeMode.entries.firstOrNull { it.name == saved } ?: ThemeMode.SYSTEM
        }
        set(value) { preferences.edit { putString("theme_mode", value.name) } }

    override var panelAppearance: PanelAppearance
        get() = PanelAppearance(
            rounded = preferences.getBoolean("rounded_active_panel", true),
            radius = preferences.getInt("panel_corner_radius", DEFAULT_PANEL_RADIUS).coerceIn(0, MAX_PANEL_RADIUS)
        )
        set(value) {
            preferences.edit {
                putBoolean("rounded_active_panel", value.rounded)
                putInt("panel_corner_radius", value.radius)
            }
        }

    override fun lastDirectory(panel: PanelId): FavoriteTarget? =
        FavoriteCodec.decode(preferences.getString("panel_${panel.number}", "").orEmpty()).singleOrNull()?.target

    override fun rememberDirectory(panel: PanelId, target: FavoriteTarget) {
        preferences.edit { putString("panel_${panel.number}", FavoriteCodec.encode(listOf(FavoriteFolder("Folder", target)))) }
    }
}
