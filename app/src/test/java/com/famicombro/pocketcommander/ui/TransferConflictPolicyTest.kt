package com.famicombro.pocketcommander.ui

import com.famicombro.pocketcommander.filesystem.ConflictChoice
import com.famicombro.pocketcommander.filesystem.ConflictItem
import com.famicombro.pocketcommander.filesystem.TransferConflict
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class TransferConflictPolicyTest {
    private val file = ConflictItem("game.zip", false, 1, null)
    private val directory = ConflictItem("game.zip", true, null, null)

    @Test
    fun applyToAllOnlyReusesCompatibleChoicesInCurrentOperation() = runBlocking {
        val policy = TransferConflictPolicy()
        val replaceable = TransferConflict(file, file, true)
        val directoryConflict = TransferConflict(directory, directory, false)
        assertEquals(ConflictChoice.REPLACE, policy.resolve(replaceable) {
            ConflictAnswer(ConflictChoice.REPLACE, true)
        })
        assertEquals(ConflictChoice.REPLACE, policy.resolve(replaceable) { error("Prompts again") })
        assertEquals(ConflictChoice.SKIP, policy.resolve(replaceable.copy(canReplace = false)) {
            ConflictAnswer(ConflictChoice.SKIP, false)
        })
        assertEquals(ConflictChoice.KEEP_BOTH, policy.resolve(directoryConflict) {
            ConflictAnswer(ConflictChoice.KEEP_BOTH, true)
        })
        assertEquals(ConflictChoice.KEEP_BOTH, policy.resolve(directoryConflict) { error("Prompts again") })
        assertEquals(ConflictChoice.REPLACE, policy.resolve(replaceable) { error("Lost compatible choice") })
        assertEquals(ConflictChoice.CANCEL, TransferConflictPolicy().resolve(replaceable) {
            ConflictAnswer(ConflictChoice.CANCEL, true)
        })
    }

    @Test
    fun selfCopiesReuseOneDecisionAcrossTypesButNotForDifferentObjects() = runBlocking {
        val policy = TransferConflictPolicy()
        val ownFile = TransferConflict(file, file, canReplace = false, sameObject = true)
        val ownDirectory = TransferConflict(directory, directory, canReplace = false, sameObject = true)
        assertEquals(ConflictChoice.SKIP, policy.resolve(ownFile) { ConflictAnswer(ConflictChoice.SKIP, true) })
        assertEquals(ConflictChoice.SKIP, policy.resolve(ownDirectory) { error("Prompts again") })
        assertEquals(ConflictChoice.KEEP_BOTH, policy.resolve(ownFile.copy(sameObject = false)) {
            ConflictAnswer(ConflictChoice.KEEP_BOTH, false)
        })
    }

    @Test
    fun applyToAllForMergeRequiresDirectoriesThatCanBeMerged() = runBlocking {
        val policy = TransferConflictPolicy()
        val folders = TransferConflict(directory, directory, canReplace = false, canMerge = true)
        assertEquals(ConflictChoice.MERGE, policy.resolve(folders) { ConflictAnswer(ConflictChoice.MERGE, true) })
        assertEquals(ConflictChoice.MERGE, policy.resolve(folders) { error("Prompts again") })
        assertEquals(ConflictChoice.SKIP, policy.resolve(folders.copy(canMerge = false)) {
            ConflictAnswer(ConflictChoice.SKIP, false)
        })
        assertEquals(ConflictChoice.KEEP_BOTH, policy.resolve(TransferConflict(file, file, canReplace = true)) {
            ConflictAnswer(ConflictChoice.KEEP_BOTH, false)
        })
    }
}
