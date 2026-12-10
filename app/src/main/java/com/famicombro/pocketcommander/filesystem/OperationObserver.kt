package com.famicombro.pocketcommander.filesystem

internal interface OperationObserver {
    fun fileStarted(name: String)
    fun bytesProcessed(count: Long)
    fun fileProcessed()
    fun fileWritten() {}
    fun verificationStarted() {}
    fun bytesVerified(count: Long) {}
    fun discoveredTotals(files: Long, bytes: Long?) {}
}
