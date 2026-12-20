package com.famicombro.pocketcommander.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import java.io.InputStream
import java.nio.ByteBuffer
import java.util.Locale

internal data class ImportedTheme(
    val name: String, val dark: Boolean, val scheme: ColorScheme, val pocket: PocketColors
)

// One list of named roles for both directions. No reflection or settings objects in the format.
private fun ImportedTheme.mapColors(role: (String, Color) -> Color) = copy(
    scheme = scheme.copy(
        primary = role("primary", scheme.primary),
        onPrimary = role("onPrimary", scheme.onPrimary),
        primaryContainer = role("primaryContainer", scheme.primaryContainer),
        onPrimaryContainer = role("onPrimaryContainer", scheme.onPrimaryContainer),
        inversePrimary = role("inversePrimary", scheme.inversePrimary),
        secondary = role("secondary", scheme.secondary),
        onSecondary = role("onSecondary", scheme.onSecondary),
        secondaryContainer = role("secondaryContainer", scheme.secondaryContainer),
        onSecondaryContainer = role("onSecondaryContainer", scheme.onSecondaryContainer),
        tertiary = role("tertiary", scheme.tertiary),
        onTertiary = role("onTertiary", scheme.onTertiary),
        tertiaryContainer = role("tertiaryContainer", scheme.tertiaryContainer),
        onTertiaryContainer = role("onTertiaryContainer", scheme.onTertiaryContainer),
        background = role("background", scheme.background),
        onBackground = role("onBackground", scheme.onBackground),
        surface = role("surface", scheme.surface),
        onSurface = role("onSurface", scheme.onSurface),
        surfaceVariant = role("surfaceVariant", scheme.surfaceVariant),
        onSurfaceVariant = role("onSurfaceVariant", scheme.onSurfaceVariant),
        surfaceTint = role("surfaceTint", scheme.surfaceTint),
        inverseSurface = role("inverseSurface", scheme.inverseSurface),
        inverseOnSurface = role("inverseOnSurface", scheme.inverseOnSurface),
        error = role("error", scheme.error),
        onError = role("onError", scheme.onError),
        errorContainer = role("errorContainer", scheme.errorContainer),
        onErrorContainer = role("onErrorContainer", scheme.onErrorContainer),
        outline = role("outline", scheme.outline),
        outlineVariant = role("outlineVariant", scheme.outlineVariant),
        scrim = role("scrim", scheme.scrim),
        surfaceBright = role("surfaceBright", scheme.surfaceBright),
        surfaceDim = role("surfaceDim", scheme.surfaceDim),
        surfaceContainerLowest = role("surfaceContainerLowest", scheme.surfaceContainerLowest),
        surfaceContainerLow = role("surfaceContainerLow", scheme.surfaceContainerLow),
        surfaceContainer = role("surfaceContainer", scheme.surfaceContainer),
        surfaceContainerHigh = role("surfaceContainerHigh", scheme.surfaceContainerHigh),
        surfaceContainerHighest = role("surfaceContainerHighest", scheme.surfaceContainerHighest),
        primaryFixed = role("primaryFixed", scheme.primaryFixed),
        primaryFixedDim = role("primaryFixedDim", scheme.primaryFixedDim),
        onPrimaryFixed = role("onPrimaryFixed", scheme.onPrimaryFixed),
        onPrimaryFixedVariant = role("onPrimaryFixedVariant", scheme.onPrimaryFixedVariant),
        secondaryFixed = role("secondaryFixed", scheme.secondaryFixed),
        secondaryFixedDim = role("secondaryFixedDim", scheme.secondaryFixedDim),
        onSecondaryFixed = role("onSecondaryFixed", scheme.onSecondaryFixed),
        onSecondaryFixedVariant = role("onSecondaryFixedVariant", scheme.onSecondaryFixedVariant),
        tertiaryFixed = role("tertiaryFixed", scheme.tertiaryFixed),
        tertiaryFixedDim = role("tertiaryFixedDim", scheme.tertiaryFixedDim),
        onTertiaryFixed = role("onTertiaryFixed", scheme.onTertiaryFixed),
        onTertiaryFixedVariant = role("onTertiaryFixedVariant", scheme.onTertiaryFixedVariant)
    ),
    pocket = pocket.copy(
        firstPanel = role("firstPanel", pocket.firstPanel),
        secondPanel = role("secondPanel", pocket.secondPanel),
        cursor = role("cursor", pocket.cursor),
        onCursor = role("onCursor", pocket.onCursor),
        toolbarCursor = role("toolbarCursor", pocket.toolbarCursor),
        selection = role("selection", pocket.selection),
        fileIcon = role("fileIcon", pocket.fileIcon),
        fileName = role("fileName", pocket.fileName),
        extension = role("extension", pocket.extension),
        secondaryText = role("secondaryText", pocket.secondaryText),
        divider = role("divider", pocket.divider),
        detectedBackground = role("detectedBackground", pocket.detectedBackground),
        detectedText = role("detectedText", pocket.detectedText)
    )
)

internal object ThemeFile {
    const val MAX_BYTES = 64 * 1024
    private val hex = Regex("#(?:[0-9a-fA-F]{6}|[0-9a-fA-F]{8})")

    fun encode(theme: ImportedTheme): String = buildString {
        val name = theme.name.replace("\\", "\\\\").replace("\"", "\\\"")
        append("{\n  \"version\": 1,\n  \"name\": \"").append(name)
        append("\",\n  \"dark\": ").append(theme.dark).append(",\n  \"colors\": {")
        var first = true
        theme.mapColors { key, color ->
            if (!first) append(',')
            first = false
            append("\n    \"").append(key).append("\": \"#")
            append(String.format(Locale.ROOT, "%08X", color.toArgb())).append('"')
            color
        }
        append("\n  }\n}\n")
    }

    fun read(input: InputStream): ImportedTheme {
        val buffer = ByteArray(MAX_BYTES + 1)
        var used = 0
        while (used < buffer.size) {
            val count = input.read(buffer, used, buffer.size - used)
            if (count < 0) break
            require(count > 0)
            used += count
        }
        require(used <= MAX_BYTES)
        val json = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(buffer, 0, used)).toString()
        val root = ThemeJson(json.removePrefix("\uFEFF")).read()
        require(root["version"] == 1L)
        val name = requireNotNull(root["name"] as? String).trim()
        require(name.length in 1..64 && name.none { it.isISOControl() || it == '\u2028' || it == '\u2029' || it in '\u202A'..'\u202E' || it in '\u2066'..'\u2069' })
        val dark = if ("dark" in root) requireNotNull(root["dark"] as? Boolean) else false
        val colors = requireNotNull(root["colors"] as? Map<*, *>)
        val base = if (dark) DarkColorScheme else LightColorScheme
        return ImportedTheme(name, dark, base, PocketColors.from(base)).mapColors { key, fallback ->
            if (key !in colors) fallback else {
                val value = requireNotNull(colors[key] as? String)
                require(hex.matches(value))
                val argb = value.drop(1).toLong(16)
                Color(if (value.length == 7) argb or 0xFF000000 else argb)
            }
        }
    }
}
