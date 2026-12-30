package com.famicombro.pocketcommander.ui

import com.famicombro.pocketcommander.R

internal enum class GridSize(val title: Int, val cellDp: Int, val iconDp: Int) {
    SMALL(R.string.grid_small, 72, 28),
    MEDIUM(R.string.grid_medium, 100, 40),
    LARGE(R.string.grid_large, 128, 56);

    fun columns(widthPx: Int, density: Float) = (widthPx / (cellDp * density)).toInt().coerceAtLeast(1)
}

internal data class PanelView(val grid: Boolean = false, val size: GridSize = GridSize.MEDIUM,
                              val previews: Int = 0) {
    fun encode() = "$grid,${size.name},$previews"

    companion object {
        fun key(panel: PanelId) = "view_${panel.number}"
        fun decode(raw: String?): PanelView {
            val value = raw ?: return PanelView()
            return PanelView(value.substringBefore(',').toBooleanStrictOrNull() ?: false,
                GridSize.entries.find { it.name == value.substringAfter(',').substringBefore(',') } ?: GridSize.MEDIUM,
                value.split(',').getOrNull(2)?.toIntOrNull()?.takeIf { it in 0..7 } ?: 0)
        }
    }
}

// Store only row boundaries. Ungrouped directories need no index allocation.
internal class GridRows(val count: Int, val columns: Int, startsGroup: ((Int) -> Boolean)? = null) {
    private val starts = startsGroup?.let { header ->
        val buffer = IntArray(count)
        var used = 0
        var next = 0
        for (i in 0 until count) {
            if (i == next || header(i)) {
                buffer[used++] = i
                next = i + columns
            }
        }
        buffer.copyOf(used)
    }
    val rows = starts?.size ?: ((count + columns - 1) / columns)
    fun start(row: Int) = if (row >= rows) count else starts?.get(row) ?: row * columns
    fun row(index: Int): Int {
        if (index < 0) return -1
        val found = starts?.binarySearch(index) ?: return index / columns
        return if (found >= 0) found else -found - 2
    }

    fun move(index: Int, direction: Int, horizontal: Boolean): Int {
        if (index !in 0 until count) return 0
        val line = row(index)
        if (horizontal) return (index + direction).coerceIn(start(line), start(line + 1) - 1)
        val target = line + direction
        if (target !in 0 until rows) return index
        return minOf(start(target) + index - start(line), start(target + 1) - 1)
    }
}
