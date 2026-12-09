package com.mediarenamer.app.storage

import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * Emulator smoke tests of the real SafDirectoryStorage + RenameTransaction against a disposable
 * test-only DocumentsProvider. User files are never touched. Physical devices and real providers
 * (SD card, USB, cloud) are NOT covered.
 */
class SafRenameSmokeTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().context
    private val resolver = ctx.contentResolver
    private lateinit var tree: Uri
    private lateinit var fixtures: File
    private lateinit var journalDir: File

    @Before fun setUp() {
        fixtures = File(ctx.cacheDir, FixtureDocumentsProvider.DIR_NAME).apply { deleteRecursively(); mkdirs() }
        journalDir = File(ctx.cacheDir, "smoke-journal").apply { deleteRecursively(); mkdirs() }
        File(fixtures, "a.mkv").writeText("a"); File(fixtures, "b.mkv").writeText("b")
        tree = DocumentsContract.buildTreeDocumentUri(FixtureDocumentsProvider.AUTHORITY, FixtureDocumentsProvider.ROOT_ID)
        ctx.grantUriPermission(ctx.packageName, tree, RW)
        resolver.takePersistableUriPermission(tree, RW)
    }

    @After fun tearDown() {
        try { resolver.releasePersistableUriPermission(tree, RW) } catch (_: SecurityException) {}
        fixtures.deleteRecursively(); journalDir.deleteRecursively()
    }

    private fun storage() = SafDirectoryStorage(resolver, tree)
    private fun tx() = RenameTransaction(storage(), FileJournalStore(journalDir))
    private fun id(name: String) = (storage().listChildren() as ListResult.Ok).children.first { it.name == name }.documentId
    private fun names() = fixtures.list()!!.sorted()

    @Test fun grantRenameAndUndo() {
        assertTrue(storage().hasGrant())
        val reqs = listOf(RenameRequest(id("a.mkv"), "a.mkv", "A (2020).mkv"), RenameRequest(id("b.mkv"), "b.mkv", "B (2021).mkv"))
        assertTrue(tx().preflight(reqs).isEmpty())
        assertEquals(TxStatus.COMPLETED, tx().execute("b1", reqs).status)
        assertEquals(listOf("A (2020).mkv", "B (2021).mkv"), names())
        assertEquals(TxStatus.COMPLETED, tx().undo("b1").status)
        assertEquals(listOf("a.mkv", "b.mkv"), names())
    }

    @Test fun collisionBlocksAndChangesNothing() {
        File(fixtures, "A (2020).mkv").writeText("x")
        val reqs = listOf(RenameRequest(id("a.mkv"), "a.mkv", "A (2020).mkv"))
        assertFalse(tx().preflight(reqs).isEmpty())
        assertEquals(TxStatus.BLOCKED, tx().execute("b2", reqs).status)
        assertEquals(listOf("A (2020).mkv", "a.mkv", "b.mkv"), names())
    }

    @Test fun interruptedBatchIsReconciledAfterRestartWithoutRetry() {
        val docId = id("a.mkv")
        // Simulate a crash after the provider renamed but before the result was journaled.
        FileJournalStore(journalDir).save(JournalBatch("b3", storage().treeId,
            listOf(JournalItem(docId, "a.mkv", "A (2020).mkv", ItemState.PENDING)), 1L))
        assertTrue(File(fixtures, "a.mkv").renameTo(File(fixtures, "A (2020).mkv")))
        val r = tx().recover("b3") // fresh objects = process restart
        assertEquals(TxStatus.COMPLETED, r.status)
        assertEquals(ItemState.APPLIED, r.batch!!.items[0].state)
        assertEquals(listOf("A (2020).mkv", "b.mkv"), names())
    }

    @Test fun interruptedBatchWhereRenameDidNotHappenIsMarkedFailed() {
        FileJournalStore(journalDir).save(JournalBatch("b4", storage().treeId,
            listOf(JournalItem(id("a.mkv"), "a.mkv", "A (2020).mkv", ItemState.PENDING)), 1L))
        val r = tx().recover("b4")
        assertEquals(ItemState.FAILED, r.batch!!.items[0].state)
        assertEquals(listOf("a.mkv", "b.mkv"), names())
    }

    @Test fun revokedPermissionBlocksEverything() {
        val reqs = listOf(RenameRequest(id("a.mkv"), "a.mkv", "A (2020).mkv"))
        resolver.releasePersistableUriPermission(tree, RW)
        assertFalse(storage().hasGrant())
        assertTrue(storage().listChildren() is ListResult.Failed)
        assertFalse(tx().preflight(reqs).isEmpty())
        assertEquals(TxStatus.BLOCKED, tx().execute("b5", reqs).status)
        assertEquals(listOf("a.mkv", "b.mkv"), names())
    }

    private companion object {
        const val RW = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    }
}
