package com.famicombro.pocketcommander.ui.theme

import android.content.res.AssetManager
import com.famicombro.pocketcommander.R

internal data class ThemeSource(val title: Int, val author: String, val license: String, val repository: String)

internal val themeSources = listOf(
    ThemeSource(R.string.family_solarized, "Ethan Schoonover", "MIT", "altercation/solarized"),
    ThemeSource(R.string.family_gruvbox, "morhetz", "MIT/X11", "morhetz/gruvbox"),
    ThemeSource(R.string.family_catppuccin, "Catppuccin", "MIT", "catppuccin/palette"),
    ThemeSource(R.string.family_tokyo, "Folke Lemaitre", "Apache-2.0", "folke/tokyonight.nvim"),
    ThemeSource(R.string.family_everforest, "sainnhe", "MIT", "sainnhe/everforest"),
    ThemeSource(R.string.family_one, "Navarasu", "MIT", "navarasu/onedark.nvim"),
    ThemeSource(R.string.family_dracula, "Dracula Theme", "MIT", "dracula/dracula-theme"),
    ThemeSource(R.string.family_nord, "Sven Greb", "MIT", "nordtheme/nord")
)

// Short blocks let the gamepad reach every line even on compact displays.
internal fun AssetManager.licenseBlocks(asset: String): List<String> = open(asset).bufferedReader().use { reader ->
    reader.readLines().chunked(3).map { it.joinToString("\n").trimEnd() }.filter { it.isNotBlank() }
}
