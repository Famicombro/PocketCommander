package com.famicombro.pocketcommander.filesystem

internal interface OperationObserver {
    fun fileStarted(name: String)
    fun bytesProcessed(count: Long)
    fun fileProcessed()
    fun fileWritten() {}
    fun fixtureProgress(created: Int, total: Int) {}
    fun deletionPrepared() {}
    fun finishing() {}
    fun cleanupStarted() {}
    fun cleanupStarted(objects: Int) = cleanupStarted()
    fun cleanupStep() {}
    fun filesKeptOnCancel(count: Int) {}
    fun sourceReadStarted() {}
    fun verificationStarted() {}
    fun bytesVerified(count: Long) {}
    fun discoveredTotals(files: Long, bytes: Long?) {}
}
