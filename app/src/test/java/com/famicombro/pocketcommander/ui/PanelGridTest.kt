package com.famicombro.pocketcommander.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class PanelGridTest {
    @Test fun motionTargetsIndividualCellsAndSkipsGroupHeaders() {
        val grid = GridRows(6, 3) { it == 2 }
        val left = grid.cellPlacement(0, 0, 300f, 0f, 80f, true)
        val right = grid.cellPlacement(0, 1, 300f, 0f, 80f, true)
        val below = grid.cellPlacement(1, 3, 300f, 110f, 190f, true)
        assertEquals(true, cursorSlidesBetween(left.index, right.index, left.count))
        assertEquals(true, cursorSlidesBetween(right.index, below.index, right.count))
        assertEquals(left.bounds.right, right.bounds.left, 0f)
        assertEquals(right.bounds.left, below.bounds.left, 0f)
        assertEquals(110f, below.bounds.top, 0f)
        val last = grid.cellPlacement(2, 5, 300f, 190f, 270f, false)
        assertEquals(100f, last.bounds.width, 0f)
        assertEquals(false, last.slides)
    }

    @Test fun releaseRevealsOnlyClippedPartInBothDirections() {
        assertEquals(0f, gridScrollStep(cursorScrollAdjustment(0, 100, 0, 200),
            -180, 1050f, 0.01f, false), 0f)
        for (dir in listOf(-1, 1)) {
            val clipped = cursorScrollAdjustment(if (dir < 0) -45 else 145, 100, 0, 200)
            fun step(offset: Int, repeating: Boolean) =
                gridScrollStep(offset, dir * 180, 1050f, 0.01f, repeating)
            assertEquals(20f * dir, step(clipped, true), 0.001f)
            assertEquals(10.5f * dir, step(clipped, false), 0.001f)
            assertEquals(3f * dir, step(dir * 3, false), 0f)
            assertEquals(0f, step(0, false), 0f)
        }
    }

    @Test fun panelPreferencesRoundTrip() {
        val saved = PanelId.entries.associate { id ->
            PanelView.key(id) to PanelView(id == PanelId.SECOND, GridSize.LARGE).encode()
        }
        assertEquals(PanelView(), PanelView.decode(null))
        assertEquals(PanelView(), PanelView.decode("invalid"))
        assertEquals(PanelView(false, GridSize.LARGE), PanelView.decode(saved["view_1"]))
        assertEquals(PanelView(true, GridSize.LARGE), PanelView.decode(saved["view_2"]))
    }

    @Test fun adaptivePanelWidths() {
        assertEquals(listOf(4, 3, 2), GridSize.entries.map { it.columns(480, 1.5f) })
        assertEquals(listOf(2, 1, 1), GridSize.entries.map { it.columns(240, 1.5f) })
        assertEquals(12, GridSize.MEDIUM.columns(2400, 2f))
        assertEquals(1, GridSize.LARGE.columns(0, 2f))
    }

    @Test fun parentAndHeadingsDoNotTakeFileSlots() {
        val grid = GridRows(9, 3) { it == 1 || it == 6 }
        assertEquals(listOf(0, 1, 4, 6, 9), (0..grid.rows).map(grid::start))
        assertEquals(1, grid.move(0, 1, false))
        assertEquals(0, grid.move(3, -1, false))
        assertEquals(5, grid.move(3, 1, false))
        assertEquals(3, grid.move(3, 1, true))
        assertEquals(4, grid.move(4, -1, true))
        assertEquals(7, grid.move(5, 1, false))
        assertEquals(7, grid.move(8, -1, true))
        assertEquals(8, grid.move(8, 1, false))
    }

    @Test fun emptyAndLargeDirectoriesKeepIndexOnResize() {
        assertEquals(0, GridRows(0, 2).rows)
        for (columns in 1..16) {
            val grid = GridRows(100001, columns)
            for (index in listOf(0, 1, 12345, 100000)) {
                assertEquals(index, grid.start(grid.row(index)) + index % columns)
            }
        }
    }
}
