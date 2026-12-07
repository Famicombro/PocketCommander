package com.famicombro.pocketcommander.input

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

internal class InputTraceBuffer(private val capacity: Int = 160) {
    private val rows = ArrayDeque<String>()
    private var sequence = 0L
    var enabled by mutableStateOf(false)
    private var revision by mutableLongStateOf(0L)

    init { require(capacity > 0) }

    fun record(time: Long, details: () -> String) {
        if (!enabled) return
        if (rows.size == capacity) rows.removeFirst()
        rows.addLast("${++sequence} @${time}ms ${details()}")
        revision++
    }

    fun snapshot(): List<String> {
        // Read the revision in composition so only the diagnostics screen observes updates.
        return if (revision == 0L) emptyList() else rows.toList()
    }

    fun clear() {
        rows.clear()
        sequence = 0
        revision++
    }
}

internal val processInputTrace = InputTraceBuffer()
