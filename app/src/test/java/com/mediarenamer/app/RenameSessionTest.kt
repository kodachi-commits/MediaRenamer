package com.mediarenamer.app

import com.mediarenamer.app.metadata.Candidate
import com.mediarenamer.app.metadata.MediaType
import com.mediarenamer.app.metadata.Provider
import com.mediarenamer.app.storage.FakeStorage
import com.mediarenamer.app.storage.ItemState
import com.mediarenamer.app.storage.JournalBatch
import com.mediarenamer.app.storage.JournalItem
import com.mediarenamer.app.storage.MemJournal
import com.mediarenamer.app.storage.Operation
import com.mediarenamer.app.storage.RenameOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RenameSessionTest {
    private val files = mapOf("a" to "a.mkv", "b" to "b.mkv", "n" to "notes.txt")
    private val tasks = ArrayDeque<() -> Unit>()
    private var ids = 0
    private lateinit var journal: MemJournal
    private lateinit var session: RenameSession

    private fun movie(t: String, y: Int) = Candidate(Provider.TMDB, "1", MediaType.MOVIE, t, y)
    private fun runAll() { while (tasks.isNotEmpty()) tasks.removeFirst()() }
    private fun newSession(j: MemJournal = MemJournal()): RenameSession {
        journal = j
        session = RenameSession(j, { tasks.addLast(it) }, { it() }, { }, { "batch${++ids}" }, { 1000L + ids })
        return session
    }
    private fun loaded(fs: FakeStorage = FakeStorage(files), j: MemJournal = MemJournal()): FakeStorage {
        newSession(j).load(fs, "Movies"); runAll(); return fs
    }
    private fun select() = session.setSelections(mapOf("a" to movie("Alpha", 2001), "b" to movie("Beta", 2002)))
    private fun names(fs: FakeStorage) = fs.docs.values.toList()

    @Test fun listsOnlyOffMainThreadAndShowsRows() {
        val fs = FakeStorage(files); newSession().load(fs, "Movies")
        assertEquals(Busy.LOADING, session.state.busy); assertTrue(session.state.rows.isEmpty()) // nothing until the task runs
        runAll()
        assertNull(session.state.busy)
        assertEquals(listOf("a.mkv", "b.mkv"), session.state.rows.map { it.originalName }) // notes.txt is not media
        assertTrue(session.state.rows.all { it.status == RowStatus.NOT_SELECTED })
    }

    @Test fun reviewReasonExplainsDisabledButtonAndMatchesRequestApproval() {
        newSession()
        assertNotNull(session.state.reviewBlockedReason) // no folder yet
        loaded()
        assertTrue(session.state.reviewBlockedReason!!.startsWith("Nothing to rename yet"))
        assertEquals(0, session.state.readyCount)
        session.setSelections(mapOf("a" to movie("Alpha", 2001)))
        assertNull(session.state.reviewBlockedReason); assertEquals(1, session.state.readyCount)
        assertTrue(session.requestApproval())
        assertNotNull(session.state.reviewBlockedReason) // confirmation already open
    }

    @Test fun happyPathRenamesOnlyAfterConfirmation() {
        val fs = loaded(); select()
        assertEquals(listOf("Alpha (2001).mkv", "Beta (2002).mkv"), session.state.rows.map { it.proposedName })
        assertTrue(session.requestApproval())
        assertEquals(0, fs.renameCalls)
        val a = session.state.approval!!
        assertEquals(2, a.count); assertEquals("Movies", a.directory)
        session.confirmApproval(a.token); runAll()
        assertEquals(listOf("Alpha (2001).mkv", "Beta (2002).mkv", "notes.txt"), names(fs))
        assertNull(session.state.approval); assertNull(session.state.busy)
        assertEquals(1, session.state.history.size)
        assertTrue(session.state.message!!.startsWith("Rename completed"))
    }

    @Test fun staleApprovalIsRejectedAfterSelectionPresetListingOrGrantChange() {
        val fs = loaded(); select()
        session.requestApproval(); var t = session.state.approval!!.token
        session.setSelections(mapOf("a" to movie("Alpha", 2001))); assertNull(session.state.approval)
        session.confirmApproval(t); runAll(); assertEquals(0, fs.renameCalls)

        session.requestApproval(); t = session.state.approval!!.token
        session.setPreset(NamingPreset.TV_SIMPLE); assertNull(session.state.approval)
        session.confirmApproval(t); runAll(); assertEquals(0, fs.renameCalls)

        session.setPreset(null); session.requestApproval(); t = session.state.approval!!.token
        fs.docs["c"] = "c.mkv"; session.refresh(); runAll()
        assertNull(session.state.approval)
        session.confirmApproval(t); runAll(); assertEquals(0, fs.renameCalls)

        session.requestApproval(); t = session.state.approval!!.token
        session.load(fs, "Movies again"); runAll()
        assertNull(session.state.approval)
        session.confirmApproval(t); runAll(); assertEquals(0, fs.renameCalls)
    }

    @Test fun doubleTapExecutesOnce() {
        val fs = loaded(); select(); session.requestApproval()
        val t = session.state.approval!!.token
        session.confirmApproval(t); session.confirmApproval(t); runAll()
        assertEquals(2, fs.renameCalls); assertEquals(1, journal.map.size)
        assertEquals(Busy.RENAMING.let { null }, session.state.busy)
    }

    @Test fun controlsRefusedWhileBusy() {
        val fs = loaded(); select(); session.requestApproval()
        session.confirmApproval(session.state.approval!!.token)
        assertEquals(Busy.RENAMING, session.state.busy)
        assertFalse(session.requestApproval()); session.refresh(); session.load(fs, "x")
        assertEquals(1, tasks.size)
        runAll()
    }

    @Test fun revokedGrantBlocksExecutionWithoutWrites() {
        val fs = loaded(); select(); session.requestApproval()
        fs.grant = false
        session.confirmApproval(session.state.approval!!.token); runAll()
        assertEquals(0, fs.renameCalls); assertTrue(journal.map.isEmpty())
        assertTrue(session.state.message!!.contains("blocked"))
        assertFalse(session.state.grantOk); assertTrue(session.state.rows.isEmpty())
        assertFalse(session.requestApproval())
    }

    @Test fun blockedAndCaseOnlyRowsCannotBeApproved() {
        val fs = loaded(FakeStorage(files + ("c" to "Alpha (2001).mkv")))
        session.setSelections(mapOf("a" to movie("Alpha", 2001)))
        assertEquals(RowStatus.CONFLICT, session.state.rows.first { it.documentId == "a" }.status)
        assertFalse(session.requestApproval()); assertEquals(0, fs.renameCalls)
        val fs2 = loaded(FakeStorage(mapOf("a" to "alpha (2001).mkv")))
        session.setSelections(mapOf("a" to movie("Alpha", 2001)))
        val row = session.state.rows.single()
        assertEquals(RowStatus.BLOCKED, row.status); assertTrue(row.reasons.single().contains("Case-only"))
        assertFalse(session.requestApproval()); assertEquals(0, fs2.renameCalls)
    }

    @Test fun partialFailureIsReportedAndJournalKept() {
        val fs = loaded(); select(); session.requestApproval()
        fs.hook = { id, _ -> if (id == "b") RenameOutcome.Unknown("provider refused") else null }
        session.confirmApproval(session.state.approval!!.token); runAll()
        assertEquals("Alpha (2001).mkv", fs.docs["a"]); assertEquals("b.mkv", fs.docs["b"])
        val items = session.state.history.single().items
        assertEquals(listOf(ItemState.APPLIED, ItemState.FAILED), items.map { it.state })
        assertTrue(session.state.message!!.contains("stopped early"))
        assertTrue(session.state.message!!.contains("journal is kept", ignoreCase = true))
    }

    private fun seed(state: ItemState, op: Operation = Operation.RENAME, orig: String = "a.mkv", req: String = "Alpha (2001).mkv") =
        MemJournal().also {
            it.save(JournalBatch("old", "tree1", listOf(JournalItem("a", orig, req, state, operation = op)), 1L))
        }

    @Test fun startupRecoversPendingWithoutRetrying() {
        val fs = loaded(FakeStorage(mapOf("a" to "Alpha (2001).mkv")), seed(ItemState.PENDING))
        assertEquals(0, fs.renameCalls)
        assertEquals(ItemState.APPLIED, session.state.history.single().items.single().state)
        assertTrue(session.state.message!!.contains("nothing was retried"))
        assertTrue(session.state.writeBlock.isEmpty())
    }

    @Test fun recoveryOnRegrantOfSameTree() {
        val fs = FakeStorage(mapOf("a" to "a.mkv")); fs.grant = false
        newSession(seed(ItemState.PENDING)).load(fs, "M"); runAll()
        assertEquals(ItemState.PENDING, journal.load("old")!!.items.single().state) // no grant: untouched
        assertEquals(1, session.state.writeBlock.size)
        fs.grant = true; session.load(fs, "M"); runAll()
        assertEquals(ItemState.FAILED, journal.load("old")!!.items.single().state) // verified not applied
        assertEquals(0, fs.renameCalls)
    }

    @Test fun ambiguousEntriesBlockWritesAndNeedEvidenceToResolve() {
        // Neither name present: provider changed the name; no evidence for either answer.
        val fs = loaded(FakeStorage(mapOf("a" to "weird.mkv", "b" to "b.mkv")), seed(ItemState.AMBIGUOUS))
        assertEquals(ItemState.AMBIGUOUS, session.state.history.single().items.single().state)
        select(); assertFalse(session.requestApproval()); assertEquals(1, session.state.writeBlock.size)
        assertNull(session.evidence("old", "a")!!.supports)
        session.resolveAmbiguous("old", "a", true); runAll()
        session.resolveAmbiguous("old", "a", false); runAll()
        assertEquals(ItemState.AMBIGUOUS, journal.load("old")!!.items.single().state)
        // The user puts the original name back; now the listing supports "did not happen".
        fs.docs["a"] = "a.mkv"; session.refresh(); runAll()
        session.resolveAmbiguous("old", "a", true); runAll()
        assertEquals(ItemState.AMBIGUOUS, journal.load("old")!!.items.single().state) // wrong claim refused
        session.resolveAmbiguous("old", "a", false); runAll()
        assertEquals(ItemState.FAILED, journal.load("old")!!.items.single().state)
        assertTrue(session.state.writeBlock.isEmpty()); assertEquals(0, fs.renameCalls)
    }

    @Test fun unreadableJournalBlocksWrites() {
        val j = object : MemJournal() { override fun load(batchId: String): JournalBatch? = throw IllegalStateException("corrupt") }
        j.map["x"] = JournalBatch("x", "t", emptyList(), 0)
        val fs = loaded(FakeStorage(files), j); select()
        assertEquals(listOf("x"), session.state.unreadableJournals)
        assertFalse(session.requestApproval())
    }

    @Test fun undoInReverseWithConfirmation() {
        val fs = loaded(); select(); session.requestApproval()
        session.confirmApproval(session.state.approval!!.token); runAll()
        val id = session.state.history.single().batchId
        assertTrue(session.requestUndo(id))
        val u = session.state.undoApproval!!
        assertEquals(listOf("Beta (2002).mkv", "Alpha (2001).mkv"), u.steps.map { it.originalName })
        assertEquals(2, fs.renameCalls)
        session.confirmUndo(u.token); runAll()
        assertEquals(listOf("a.mkv", "b.mkv", "notes.txt"), names(fs))
        assertTrue(session.state.history.single().items.all { it.state == ItemState.UNDONE })
    }

    @Test fun undoConflictIsReportedAndJournalPreserved() {
        val fs = loaded(); select(); session.requestApproval()
        session.confirmApproval(session.state.approval!!.token); runAll()
        val id = session.state.history.single().batchId
        session.requestUndo(id); val t = session.state.undoApproval!!.token
        fs.docs["z"] = "b.mkv" // original name of the last item is now occupied
        session.confirmUndo(t); runAll()
        assertTrue(session.state.message!!.contains("stopped early"))
        val items = journal.load(id)!!.items
        assertTrue(items.all { it.state == ItemState.APPLIED }); assertNotNull(items.last().error)
        assertEquals("Beta (2002).mkv", fs.docs["b"])
    }

    @Test fun staleUndoApprovalRejectedAfterListingChange() {
        val fs = loaded(); select(); session.requestApproval()
        session.confirmApproval(session.state.approval!!.token); runAll()
        session.requestUndo(session.state.history.single().batchId); val t = session.state.undoApproval!!.token
        fs.docs["c"] = "c.mkv"; session.refresh(); runAll()
        assertNull(session.state.undoApproval)
        val calls = fs.renameCalls
        session.confirmUndo(t); runAll(); assertEquals(calls, fs.renameCalls)
    }

    @Test fun restartNeverReplaysACompletedBatch() {
        val fs = loaded(); select(); session.requestApproval()
        session.confirmApproval(session.state.approval!!.token); runAll()
        val calls = fs.renameCalls; val j = journal
        newSession(j).load(fs, "Movies"); runAll() // simulated restart: approvals are memory-only
        assertEquals(calls, fs.renameCalls); assertNull(session.state.approval)
        assertFalse(session.requestApproval())
    }

    // ---------- associated subtitles ----------

    private val withSubs = files + mapOf("as" to "a.srt", "ae" to "a.en.srt", "af" to "a.FR.forced.SRT", "bs" to "b.srt", "x" to "unrelated.srt")

    @Test fun subtitlesFollowApprovedVideoNameAndPreserveSuffixAndExtension() {
        val fs = loaded(FakeStorage(withSubs)); select()
        val subs = session.state.rows.filter { it.subtitleOf != null }
        assertEquals(setOf("Alpha (2001).srt", "Alpha (2001).en.srt", "Alpha (2001).FR.forced.SRT", "Beta (2002).srt"), subs.map { it.proposedName }.toSet())
        assertTrue(subs.all { it.status == RowStatus.READY }); assertEquals(0, fs.renameCalls)
        session.requestApproval()
        val a = session.state.approval!!
        assertEquals(6, a.count); assertTrue(a.requests.any { it.originalName == "a.FR.forced.SRT" })
        session.confirmApproval(a.token); runAll()
        assertEquals("Alpha (2001).FR.forced.SRT", fs.docs["af"]); assertEquals("unrelated.srt", fs.docs["x"])
        assertEquals("notes.txt", fs.docs["n"])
    }

    @Test fun unselectedVideoLeavesItsSubtitlesAlone() {
        loaded(FakeStorage(withSubs)); session.setSelections(mapOf("a" to movie("Alpha", 2001)))
        assertTrue(session.state.rows.none { it.originalName == "b.srt" })
    }

    @Test fun disabledToggleRenamesNoSubtitlesAndRestoresOnEnable() {
        val fs = loaded(FakeStorage(withSubs)); select()
        session.requestApproval(); val t = session.state.approval!!.token
        session.setRenameSubtitles(false)
        assertNull(session.state.approval) // stale approval discarded
        assertTrue(session.state.rows.none { it.subtitleOf != null }); assertTrue(session.state.subtitleNotes.isEmpty())
        session.requestApproval(); assertEquals(2, session.state.approval!!.count)
        session.confirmApproval(t); runAll(); assertEquals(0, fs.renameCalls)
        session.confirmApproval(session.state.approval!!.token); runAll()
        assertEquals("a.srt", fs.docs["as"])
        session.setRenameSubtitles(true) // videos already renamed, so the old a.*.srt files no longer match any video
        assertEquals(0, session.state.rows.count { it.subtitleOf != null })
    }

    @Test fun subtitleTargetCollisionBlocksWholeBatch() {
        val fs = loaded(FakeStorage(withSubs + ("c" to "alpha (2001).EN.srt"))); select()
        val bad = session.state.rows.single { it.documentId == "ae" }
        assertEquals(RowStatus.CONFLICT, bad.status)
        assertFalse(session.requestApproval()); assertEquals(0, fs.renameCalls)
        assertNotNull(session.state.reviewBlockedReason)
    }

    @Test fun duplicateVideoTargetsCollideTheirSubtitlesToo() {
        loaded(FakeStorage(mapOf("a" to "a.mkv", "b" to "b.mkv", "as" to "a.srt", "bs" to "b.srt")))
        session.setSelections(mapOf("a" to movie("Same", 2001), "b" to movie("Same", 2001)))
        assertTrue(session.state.rows.filter { it.subtitleOf != null }.all { it.status == RowStatus.CONFLICT })
        assertFalse(session.requestApproval())
    }

    @Test fun ambiguousSubtitlesAreReportedAndUntouched() {
        val fs = loaded(FakeStorage(mapOf("a" to "a.mkv", "a2" to "a.mp4", "as" to "a.srt", "ae" to "a.en.srt")))
        session.setSelections(mapOf("a" to movie("Alpha", 2001)))
        assertEquals(2, session.state.subtitleNotes.size)
        assertTrue(session.state.rows.none { it.subtitleOf != null })
        session.requestApproval(); session.confirmApproval(session.state.approval!!.token); runAll()
        assertEquals("a.srt", fs.docs["as"])
    }

    @Test fun subtitleFailureStopsBatchAndUndoRestoresEverything() {
        val fs = loaded(FakeStorage(mapOf("a" to "a.mkv", "as" to "a.srt", "ae" to "a.en.srt")))
        session.setSelections(mapOf("a" to movie("Alpha", 2001)))
        session.requestApproval()
        fs.hook = { id, _ -> if (id == "ae") RenameOutcome.Unknown("provider refused") else null }
        session.confirmApproval(session.state.approval!!.token); runAll()
        val items = session.state.history.single().items
        assertEquals(ItemState.APPLIED, items.first { it.documentId == "a" }.state)
        assertEquals(ItemState.FAILED, items.first { it.documentId == "ae" }.state)
        assertTrue(session.state.message!!.contains("stopped early"))
        fs.hook = null
        val id = session.state.history.single().batchId
        assertTrue(session.requestUndo(id))
        assertEquals(listOf("a.mkv"), session.state.undoApproval!!.steps.map { it.requestedName }.filter { it.endsWith(".mkv") })
        session.confirmUndo(session.state.undoApproval!!.token); runAll()
        assertEquals(setOf("a.mkv", "a.srt", "a.en.srt"), fs.docs.values.toSet())
    }

    @Test fun fullBatchUndoReversesSubtitlesBeforeVideo() {
        val fs = loaded(FakeStorage(withSubs)); select(); session.requestApproval()
        session.confirmApproval(session.state.approval!!.token); runAll()
        val id = session.state.history.single().batchId
        session.requestUndo(id)
        assertEquals(6, session.state.undoApproval!!.count)
        session.confirmUndo(session.state.undoApproval!!.token); runAll()
        assertEquals(withSubs.values.toSet(), fs.docs.values.toSet())
    }

    @Test fun interruptedSubtitleRenameIsRecoveredFromJournalWithoutRetry() {
        val j = MemJournal()
        j.save(JournalBatch("old", "tree1", listOf(
            JournalItem("a", "a.mkv", "Alpha (2001).mkv", ItemState.APPLIED),
            JournalItem("as", "a.srt", "Alpha (2001).srt", ItemState.PENDING)), 1L))
        val fs = loaded(FakeStorage(mapOf("a" to "Alpha (2001).mkv", "as" to "Alpha (2001).srt")), j)
        assertEquals(0, fs.renameCalls)
        assertEquals(listOf(ItemState.APPLIED, ItemState.APPLIED), j.load("old")!!.items.map { it.state })
    }
}
