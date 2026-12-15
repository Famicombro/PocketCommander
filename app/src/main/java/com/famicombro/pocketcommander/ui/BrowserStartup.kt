package com.famicombro.pocketcommander.ui

import android.content.Context
import androidx.core.content.edit

internal enum class StartupDestination { HOME, LAST_DIRECTORIES }

internal interface BrowserStartup {
    var destination: StartupDestination
    var showHiddenFiles: Boolean
        get() = false
        set(_) {}
    var showDates: Boolean
        get() = false
        set(_) {}
    var panelAppearance: PanelAppearance
        get() = PanelAppearance()
        set(_) {}
    fun lastDirectory(panel: PanelId): FavoriteTarget?
    fun rememberDirectory(panel: PanelId, target: FavoriteTarget)
}

internal class BrowserStartupPreferences(context: Context) : BrowserStartup {
    private val preferences = context.applicationContext.getSharedPreferences("browser_startup", Context.MODE_PRIVATE)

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
