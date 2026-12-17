package com.famicombro.pocketcommander.filesystem

import android.content.Intent
import android.provider.DocumentsContract.Document
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.nio.file.Files

class ProviderAccessTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun persistOnlyLiveOfferedModesAndUpgradeOldReadGrant() {
        val offered = TREE_MODES or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
        var saved = 0
        val calls = mutableListOf<Int>()
        fun select(flags: Int, live: Int) = persistTreeModes(flags, live, saved) {
            calls.add(it)
            saved = saved or it
        }
        select(TREE_MODES, TREE_MODES)
        select(offered, 0)
        assertTrue(calls.isEmpty())
        select(offered, TREE_READ)
        assertEquals(Grant.READ_ONLY, treeGrant(saved))
        select(offered, TREE_MODES)
        select(offered, TREE_MODES)
        assertEquals(listOf(TREE_READ, TREE_WRITE), calls)
        assertEquals(Grant.READ_WRITE, treeGrant(saved))
        saved = 0
        select(offered, TREE_MODES)
        assertEquals(TREE_MODES, calls.last())
        assertEquals(Grant.READ_WRITE, treeGrant(saved))
        assertEquals(Grant.NONE, treeGrant(0))
    }

    @Test fun persistenceFailureFallsBackToReadAndNeverInventsWrite() {
        var saved = 0
        persistTreeModes(TREE_MODES or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION, TREE_MODES, 0) {
            if (it and TREE_WRITE != 0) throw SecurityException()
            saved = it
        }
        assertEquals(TREE_READ, saved)
        val flags = Document.FLAG_DIR_SUPPORTS_CREATE
        val read = safAccess(true, flags, true, treeGrant(saved))
        assertTrue(read.allows(Ability.LIST))
        assertTrue(Ability.CREATE_DIRECTORY in read.supported)
        assertFalse(read.allows(Ability.CREATE_DIRECTORY))
        assertFalse(read.copy(grant = Grant.NONE).allows(Ability.LIST))
        assertTrue(read.copy(grant = Grant.READ_WRITE).allows(Ability.CREATE_DIRECTORY))
        assertFalse(safAccess(true, 0, true, Grant.READ_WRITE).allows(Ability.WRITE))
        assertFalse(safAccess(false, Document.FLAG_SUPPORTS_WRITE, false, Grant.READ_WRITE)
            .allows(Ability.SAFE_REPLACE))
    }

    @Test fun crossProviderAliasesCannotBeWrittenOrDeletedDuringRollback() = runBlocking {
        val authority = "com.android.externalstorage.documents"
        assertNull(externalDocumentAddress(authority, "home:save"))
        assertNull(externalDocumentAddress("other", "primary:save"))
        val root = temporary.root.toPath().toRealPath()
        val file = Files.writeString(root.resolve("save"), "original")
        val source = LocalOperationNode(root, file, volumeId = "PRIMARY")
        val folder = LocalOperationNode(root, Files.createDirectory(root.resolve("backup")), volumeId = "primary")
        val alias = object : OperationNode by source {
            override val address = ObjectAddress(external = externalDocumentAddress(authority, "primary:SAVE"),
                document = "storage" to "different-id", tree = "other-tree")
        }
        val destination = object : OperationNode by folder {
            override fun create(name: String, directory: Boolean) = alias
        }
        for (move in listOf(false, true)) {
            val failure = runCatching { FileOperations().copy(source, destination, TransferOptions(move = move)) }
            assertTrue(failure.exceptionOrNull() is IOException)
            assertEquals("original", Files.readString(file))
        }
        val nested = ObjectAddress(external = externalDocumentAddress(authority, "primary:Backup/child"))
        assertEquals(Relation.SAME, source.address.relation(alias.address))
        assertEquals(Relation.DESCENDANT, folder.address.relation(nested))
        val unknown = object : OperationNode by alias {
            override val address = ObjectAddress(document = "other" to "id")
        }
        assertNull(source.prepareReplacement(unknown))
        assertTrue(runCatching { FileOperations().copy(unknown, folder, TransferOptions(move = true)) }.isFailure)
        assertEquals("original", Files.readString(file))
    }
}
