package com.mediarenamer.app.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** In-memory provider. Fault knobs simulate real-provider misbehaviour. */
class FakeStorage(files: Map<String, String>) : DirectoryStorage {
    override val treeId = "tree1"
    val docs = LinkedHashMap(files) // documentId -> name
    var grant = true
    var listFailure: ListFailure? = null
    var canRename: Boolean? = true
    var renameCalls = 0
    /** Called with (id,name) instead of the normal rename when set; return null to fall through. */
    var hook: ((String, String) -> RenameOutcome?)? = null

    override fun hasGrant() = grant
    override fun listChildren(): ListResult =
        listFailure?.let { ListResult.Failed(it, "fake") }
            ?: ListResult.Ok(docs.map { (id, n) -> StorageEntry(id, n, "uri:$id", false, canRename) })
    override fun rename(documentId: String, newName: String): RenameOutcome {
        renameCalls++
        hook?.invoke(documentId, newName)?.let { return it }
        if (docs.values.any { it.equals(newName, true) }) return RenameOutcome.Unknown("exists")
        docs[documentId] = newName
        return RenameOutcome.Success(documentId, "uri:$documentId", newName)
    }
}

open class MemJournal : JournalStore {
    val map = HashMap<String, JournalBatch>()
    var failAfterSaves: Int? = null
    var saves = 0
    override fun save(batch: JournalBatch) {
        if (failAfterSaves != null && saves >= failAfterSaves!!) throw JournalWriteException("disk full")
        saves++; map[batch.batchId] = batch
    }
    override fun load(batchId: String): JournalBatch? = map[batchId]
    override fun listBatchIds() = map.keys.sorted()
}

class RenameTransactionTest {
    private val base = mapOf("a" to "a.mkv", "b" to "b.mkv", "other" to "keep.txt")
    private fun req(id: String, from: String, to: String) = RenameRequest(id, from, to)
    private val two = listOf(req("a", "a.mkv", "A1.mkv"), req("b", "b.mkv", "B1.mkv"))

    @Test fun happyPathAndUndoInReverse() {
        val s = FakeStorage(base); val j = MemJournal()
        val tx = RenameTransaction(s, j)
        val r = tx.execute("b1", two)
        assertEquals(TxStatus.COMPLETED, r.status)
        assertEquals(listOf("A1.mkv", "B1.mkv", "keep.txt"), s.docs.values.toList())
        assertTrue(j.load("b1")!!.items.all { it.state == ItemState.APPLIED })
        val order = ArrayList<String>()
        s.hook = { id, _ -> order += id; null }
        assertEquals(TxStatus.COMPLETED, tx.undo("b1").status)
        assertEquals(listOf("b", "a"), order)
        assertEquals(listOf("a.mkv", "b.mkv", "keep.txt"), s.docs.values.toList())
        assertTrue(j.load("b1")!!.items.all { it.state == ItemState.UNDONE })
    }

    @Test fun collisionWithUnselectedSiblingBlocksEverything() {
        val s = FakeStorage(base)
        val r = RenameTransaction(s, MemJournal()).execute("b1", listOf(req("a", "a.mkv", "KEEP.txt")))
        assertEquals(TxStatus.BLOCKED, r.status); assertEquals(0, s.renameCalls)
    }

    @Test fun caseOnlyAndDuplicateTargetsBlocked() {
        val s = FakeStorage(base); val tx = RenameTransaction(s, MemJournal())
        assertEquals(TxStatus.BLOCKED, tx.execute("b1", listOf(req("a", "a.mkv", "A.MKV"))).status)
        assertEquals(TxStatus.BLOCKED, tx.execute("b2", listOf(req("a", "a.mkv", "x.mkv"), req("b", "b.mkv", "X.mkv"))).status)
        assertEquals(0, s.renameCalls)
    }

    @Test fun revokedGrantListingFailureAndUnknownCapabilityFailClosed() {
        val s = FakeStorage(base); val tx = RenameTransaction(s, MemJournal())
        s.grant = false
        assertEquals(TxStatus.BLOCKED, tx.execute("b1", two).status)
        s.grant = true; s.listFailure = ListFailure.INCOMPLETE
        assertEquals(TxStatus.BLOCKED, tx.execute("b2", two).status)
        s.listFailure = null; s.canRename = null
        assertEquals(TxStatus.BLOCKED, tx.execute("b3", two).status)
        s.canRename = false
        assertEquals(TxStatus.BLOCKED, tx.execute("b4", two).status)
        assertEquals(0, s.renameCalls)
    }

    @Test fun fileNotInGrantedTreeIsBlocked() {
        val s = FakeStorage(base)
        val r = RenameTransaction(s, MemJournal()).execute("b1", listOf(req("zzz", "a.mkv", "n.mkv")))
        assertEquals(TxStatus.BLOCKED, r.status)
    }

    @Test fun providerReturnsChangedUriButCorrectNameIsApplied() {
        val s = FakeStorage(base); val j = MemJournal()
        s.hook = { id, n -> s.docs.remove(id); s.docs["new-$id"] = n; RenameOutcome.Success("new-$id", "uri:new-$id", n) }
        val r = RenameTransaction(s, j).execute("b1", listOf(req("a", "a.mkv", "A1.mkv")))
        assertEquals(TxStatus.COMPLETED, r.status)
        val item = j.load("b1")!!.items[0]
        assertEquals("new-a", item.resultDocumentId)
        // undo follows the new identity
        assertEquals(TxStatus.COMPLETED, RenameTransaction(s, j).undo("b1").status)
        assertTrue(s.docs.containsValue("a.mkv"))
    }

    @Test fun providerChangesNameIsAmbiguousAndStops() {
        val s = FakeStorage(base); val j = MemJournal()
        s.hook = { id, _ -> s.docs[id] = "A1 (1).mkv"; RenameOutcome.Success(id, "uri:$id", "A1 (1).mkv") }
        val r = RenameTransaction(s, j).execute("b1", two)
        assertEquals(TxStatus.STOPPED, r.status)
        assertEquals(1, s.renameCalls)
        val items = j.load("b1")!!.items
        assertEquals(ItemState.AMBIGUOUS, items[0].state)
        assertEquals(ItemState.FAILED, items[1].state)
        // undo refuses while unresolved
        assertEquals(TxStatus.BLOCKED, RenameTransaction(s, j).undo("b1").status)
    }

    @Test fun partialFailureStopsAndKeepsEarlierApplied() {
        val s = FakeStorage(base); val j = MemJournal()
        s.hook = { id, n -> if (id == "b") RenameOutcome.Unknown("boom") else null }
        val r = RenameTransaction(s, j).execute("b1", two)
        assertEquals(TxStatus.STOPPED, r.status)
        val items = j.load("b1")!!.items
        assertEquals(ItemState.APPLIED, items[0].state)
        assertEquals(ItemState.FAILED, items[1].state)
        assertEquals("b.mkv", s.docs["b"])
    }

    @Test fun collisionAppearingBetweenPreflightAndMutationStopsWithoutOverwrite() {
        val s = FakeStorage(base); val j = MemJournal()
        s.hook = { id, _ -> if (id == "a") { s.docs["c"] = "B1.mkv" }; null } // a renamed, then B1.mkv appears
        val r = RenameTransaction(s, j).execute("b1", two)
        assertEquals(TxStatus.STOPPED, r.status)
        assertEquals("b.mkv", s.docs["b"])
        assertEquals(1, s.renameCalls)
    }

    @Test fun journalWriteFailureBeforeFirstMutationChangesNothing() {
        val s = FakeStorage(base); val j = MemJournal(); j.failAfterSaves = 0
        val r = RenameTransaction(s, j).execute("b1", two)
        assertEquals(TxStatus.JOURNAL_FAILURE, r.status); assertEquals(0, s.renameCalls)
    }

    @Test fun journalWriteFailureBeforeIntentPreventsMutation() {
        val s = FakeStorage(base); val j = MemJournal(); j.failAfterSaves = 1 // initial save ok, intent save fails
        val r = RenameTransaction(s, j).execute("b1", two)
        assertEquals(TxStatus.JOURNAL_FAILURE, r.status); assertEquals(0, s.renameCalls)
    }

    @Test fun journalFailureAfterRenameLeavesPendingAndRecoveryVerifies() {
        val s = FakeStorage(base); val j = MemJournal(); j.failAfterSaves = 2 // initial + intent ok, result fails
        val r = RenameTransaction(s, j).execute("b1", two)
        assertEquals(TxStatus.JOURNAL_FAILURE, r.status); assertEquals(1, s.renameCalls)
        assertEquals(ItemState.PENDING, j.load("b1")!!.items[0].state)
        j.failAfterSaves = null
        val rec = RenameTransaction(s, j).recover("b1")
        assertEquals(1, s.renameCalls) // never retried
        val items = rec.batch!!.items
        assertEquals(ItemState.APPLIED, items[0].state)
        assertEquals(ItemState.FAILED, items[1].state) // was QUEUED
        assertEquals(TxStatus.COMPLETED, rec.status)
    }

    @Test fun crashBeforeProviderCallRecoversAsNotApplied() {
        val s = FakeStorage(base); val j = MemJournal()
        j.map["c1"] = JournalBatch("c1", "tree1", listOf(JournalItem("a", "a.mkv", "A1.mkv", ItemState.PENDING)), 0)
        val r = RenameTransaction(s, j).recover("c1")
        assertEquals(ItemState.FAILED, r.batch!!.items[0].state); assertEquals(0, s.renameCalls)
    }

    @Test fun recoveryWithUnverifiableStateIsAmbiguousUntilConfirmed() {
        val s = FakeStorage(mapOf("a" to "something else.mkv")); val j = MemJournal()
        j.map["c1"] = JournalBatch("c1", "tree1", listOf(JournalItem("a", "a.mkv", "A1.mkv", ItemState.PENDING)), 0)
        val tx = RenameTransaction(s, j)
        assertEquals(ItemState.AMBIGUOUS, tx.recover("c1").batch!!.items[0].state)
        assertEquals(TxStatus.STOPPED, tx.recover("c1").status) // preserved, not evicted
        assertEquals(TxStatus.BLOCKED, tx.undo("c1").status)
        assertEquals(ItemState.FAILED, tx.confirm("c1", "a", applied = false).batch!!.items[0].state)
        assertEquals(0, s.renameCalls)
    }

    @Test fun undoBlockedWhenOriginalNameOccupiedAndNothingOverwritten() {
        val s = FakeStorage(base); val j = MemJournal(); val tx = RenameTransaction(s, j)
        tx.execute("b1", two)
        s.docs["new"] = "b.mkv" // someone created the original name of the last item
        val before = s.renameCalls
        val r = tx.undo("b1")
        assertEquals(TxStatus.STOPPED, r.status); assertEquals(before, s.renameCalls)
        assertEquals("B1.mkv", s.docs["b"])
        assertEquals(ItemState.APPLIED, j.load("b1")!!.items[1].state)
    }

    @Test fun undoBlockedWhenFileWasRenamedExternallyOrGrantRevoked() {
        val s = FakeStorage(base); val j = MemJournal(); val tx = RenameTransaction(s, j)
        tx.execute("b1", two)
        s.grant = false
        assertEquals(TxStatus.STOPPED, tx.undo("b1").status)
        s.grant = true; s.docs["b"] = "moved.mkv"
        assertEquals(TxStatus.STOPPED, tx.undo("b1").status)
    }

    @Test fun batchIdCannotBeReused() {
        val s = FakeStorage(base); val tx = RenameTransaction(s, MemJournal())
        tx.execute("b1", listOf(req("a", "a.mkv", "A1.mkv")))
        assertEquals(TxStatus.BLOCKED, tx.execute("b1", listOf(req("b", "b.mkv", "B1.mkv"))).status)
    }

    @Test fun fileJournalRoundTripsAtomicallyAndRejectsUnsafeIds() {
        val dir = TemporaryFolder().also { it.create() }.newFolder()
        val store = FileJournalStore(dir)
        val b = JournalBatch("id-1", "tree", listOf(
            JournalItem("d", "o.mkv", "n.mkv", ItemState.AMBIGUOUS, "r", "u", "n.mkv", "err", Operation.UNDO),
            JournalItem("e", "p", "q"),
        ), 42)
        store.save(b)
        assertEquals(b, store.load("id-1"))
        assertEquals(listOf("id-1"), store.listBatchIds())
        assertFalse(dir.listFiles()!!.any { it.name.endsWith(".tmp") })
        try { store.load("../x"); throw AssertionError("expected failure") } catch (_: IllegalArgumentException) {}
    }
}
