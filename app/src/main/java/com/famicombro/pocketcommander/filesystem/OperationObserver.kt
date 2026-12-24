package com.famicombro.pocketcommander.filesystem

internal interface OperationObserver {
    fun fileStarted(name: String)
    fun bytesProcessed(count: Long)
    fun fileProcessed()
    fun fileWritten() {}
    fun preparing() {}
    fun mergeStarted(files: Long, bytes: Long?) {}
    fun copyingStarted(files: Long, bytes: Long?) {}
    fun fixtureProgress(created: Int, total: Int) {}
    fun deletionPrepared() {}
    fun deletionPrepared(files: Long) = deletionPrepared()
    fun sourceRemovalStarted(files: Long, verificationBytes: Long?, verifiesContents: Boolean) {}
    fun sourceRemoved() {}
    fun finishing() {}
    fun cleanupStarted() {}
    fun cleanupStarted(objects: Int) = cleanupStarted()
    fun cleanupStep() {}
    fun filesKeptOnCancel(count: Int) {}
    fun sourceReadStarted() {}
    fun verificationStarted() {}
    fun verificationStarted(files: Long, bytes: Long?) = verificationStarted()
    fun sourceVerificationStarted(files: Long, bytes: Long?) {}
    fun sourceBytesVerified(count: Long) {}
    fun sourceFileVerified() {}
    fun bytesVerified(count: Long) {}
    fun discoveredTotals(files: Long, bytes: Long?) {}
}
