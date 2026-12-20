package com.famicombro.pocketcommander.ui

import androidx.compose.material3.Typography
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.TextUnit
import com.famicombro.pocketcommander.R

internal enum class FontSizeOption(val percent: Int, val title: Int) {
    EXTRA_SMALL(80, R.string.font_extra_small),
    SMALL(90, R.string.font_small),
    DEFAULT(100, R.string.font_default),
    LARGE(110, R.string.font_large),
    EXTRA_LARGE(120, R.string.font_extra_large);

    val factor get() = percent / 100f
    val detailLines get() = if (percent > DEFAULT.percent) 2 else 1

    companion object {
        fun restore(percent: Int) = entries.firstOrNull { it.percent == percent } ?: DEFAULT
    }
}

internal val LocalFontSize = compositionLocalOf { FontSizeOption.DEFAULT }

// Keep sp units so that Compose still applies Android's system font scaling.
internal fun Typography.forFontSize(option: FontSizeOption): Typography {
    if (option == FontSizeOption.DEFAULT) return this
    fun TextUnit.scaled() = if (isSp) this * option.factor else this
    fun TextStyle.scaled() = copy(
        fontSize = fontSize.scaled(), lineHeight = lineHeight.scaled(), letterSpacing = letterSpacing.scaled()
    )
    return copy(
        displayLarge = displayLarge.scaled(), displayMedium = displayMedium.scaled(), displaySmall = displaySmall.scaled(),
        headlineLarge = headlineLarge.scaled(), headlineMedium = headlineMedium.scaled(), headlineSmall = headlineSmall.scaled(),
        titleLarge = titleLarge.scaled(), titleMedium = titleMedium.scaled(), titleSmall = titleSmall.scaled(),
        bodyLarge = bodyLarge.scaled(), bodyMedium = bodyMedium.scaled(), bodySmall = bodySmall.scaled(),
        labelLarge = labelLarge.scaled(), labelMedium = labelMedium.scaled(), labelSmall = labelSmall.scaled()
    )
}
