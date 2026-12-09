package com.famicombro.pocketcommander.ui

import com.famicombro.pocketcommander.filesystem.SharedVolume
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class FavoriteMenuTest {
    private val first = FavoriteTarget.Private(listOf("one"))
    private val second = FavoriteTarget.Private(listOf("two"))
    private val third = FavoriteTarget.Private(listOf("three"))
    private val entries = listOf(first, second, third).map { FavoriteFolder(it.segments.single(), it) }
    private val device = FavoriteRow(FavoriteSystemRow.DEVICE, "Device", 0)
    private val sd = FavoriteRow(FavoriteSystemRow.SD, "SD", 0)
    private val usb = FavoriteRow(FavoriteSystemRow.Usb("001"), "USB", 0)
    private val rows = listOf(device, sd, usb) + entries.map { FavoriteRow(it.target, it.name, 0) }

    @Test
    fun navigationCyclesAndGroupSelectionSkipsSystemRows() {
        val state = FavoriteMenuState()
        state.move(rows, -1)
        assertEquals(third, state.cursor)
        state.move(rows, 1)
        assertEquals(device.key, state.cursor)
        state.beginSelect(device)
        assertTrue(state.selected.isEmpty())
        state.point(rows[3])
        state.beginSelect(rows[3])
        state.move(rows, -1)
        state.move(rows, -1)
        state.move(rows, -1)
        state.move(rows, -1)
        state.endHold()
        assertEquals(setOf(first, third), state.selected)
        state.openCommands(rows, entries)
        assertEquals(listOf(FavoriteCommand.REMOVE_SELECTED, FavoriteCommand.CLEAR), state.commands)
    }

    @Test
    fun cursorKeepsIdentityAfterReorderAndPrefersNextAfterRemoval() {
        val state = FavoriteMenuState()
        state.point(rows[4])
        state.openCommands(rows, entries)
        assertEquals(listOf(FavoriteCommand.UP, FavoriteCommand.DOWN, FavoriteCommand.RENAME, FavoriteCommand.REMOVE), state.commands)
        val reordered = rows.toMutableList().apply { add(3, removeAt(4)) }
        assertEquals(3, state.index(reordered))
        state.removed(rows, setOf(second))
        assertEquals(third, state.cursor)
        state.removed(rows.filter { it.target != second }, setOf(third))
        assertEquals(first, state.cursor)
        state.point(sd)
        state.dismissCommands()
        state.openCommands(rows, entries)
        assertTrue(state.commands.isEmpty())
    }

    @Test
    fun sdShortcutUsesDiscoveredDescriptionAndExcludesUsb() {
        val usb = SharedVolume(File("removable-1"), "USB drive", false, false, "001")
        val card = SharedVolume(File("removable-2"), "SanDisk microSDXC", true, false, "002")
        assertNull(findFavoriteSdCard(listOf(usb)))
        assertEquals(card, findFavoriteSdCard(listOf(usb, card)))
        val secondDrive = FavoriteUsb("003", "Second USB")
        val detected = listOf(FavoriteUsb("001", "USB drive"), secondDrive)
        assertEquals(detected, favoriteUsbRows(listOf(usb, card), detected))
        assertEquals(listOf(secondDrive), favoriteUsbRows(emptyList(), listOf(secondDrive)))
    }
}
