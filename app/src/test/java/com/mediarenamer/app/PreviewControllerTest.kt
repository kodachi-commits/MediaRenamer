package com.mediarenamer.app

import com.mediarenamer.app.metadata.*
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class PreviewControllerTest {
    private class Req(val hint: MediaHint, val cb: (LookupResult) -> Unit, val token: CancellationToken)

    private val reqs = mutableListOf<Req>()
    private val posted = ArrayDeque<() -> Unit>()
    private var changes = 0
    private lateinit var c: PreviewController

    private val a = Candidate(Provider.TVMAZE, "1", MediaType.TV, "Show A", 2019)
    private val b = Candidate(Provider.TVMAZE, "2", MediaType.TV, "Show B", 2020)

    @Before fun setUp() {
        c = PreviewController(
            startLookup = { h, cb -> CancellationToken().also { reqs += Req(h, cb, it) } },
            post = { posted += it },
            onChange = { changes++ },
        )
    }

    private fun flush() { while (posted.isNotEmpty()) posted.removeFirst()() }
    private fun files(vararg n: String) = c.setFiles(n.map { it to FilenameParser.parse(it) })
    private fun needs(vararg cs: Candidate) = LookupResult.Success(CandidateMatcher.Outcome.NeedsSelection(cs.toList()))

    @Test fun startsLoadingAndKeepsHint() {
        files("Show.S01E02.mkv")
        assertEquals(LookupState.Loading, c.current[0].state)
        assertEquals(1, c.current[0].hint.season)
        assertEquals(1, reqs.size)
    }

    @Test fun ambiguousResultIsNeverAutoSelected() {
        files("Show.S01E02.mkv")
        reqs[0].cb(needs(a, b)); flush()
        val s = c.current[0].state as LookupState.Candidates
        assertNull(s.suggested); assertNull(c.current[0].selected)
    }

    @Test fun preferredIsSuggestedButNotSelected() {
        files("Show.S01E02.mkv")
        reqs[0].cb(LookupResult.Success(CandidateMatcher.Outcome.Preferred(a, listOf(b)))); flush()
        val s = c.current[0].state as LookupState.Candidates
        assertEquals(a, s.suggested); assertNull(c.current[0].selected)
    }

    @Test fun explicitSelectionAndClear() {
        files("Show.S01E02.mkv")
        reqs[0].cb(needs(a, b)); flush()
        c.select(0, b); assertEquals(b, c.current[0].selected)
        c.select(0, null); assertNull(c.current[0].selected)
    }

    @Test fun selectingUnofferedCandidateIsRejected() {
        files("Show.S01E02.mkv")
        reqs[0].cb(needs(a)); flush()
        c.select(0, b); assertNull(c.current[0].selected)
    }

    @Test fun noMatchAndErrorKeepHintAndRetry() {
        files("Show.S01E02.mkv")
        reqs[0].cb(LookupResult.Success(CandidateMatcher.Outcome.NoMatch)); flush()
        assertEquals(LookupState.NoMatch, c.current[0].state)
        c.retry(0); assertEquals(LookupState.Loading, c.current[0].state)
        reqs[1].cb(LookupResult.Failure(MetadataError(ErrorKind.NETWORK, "x"))); flush()
        assertTrue(c.current[0].state is LookupState.Failed)
        assertEquals("Show", c.current[0].hint.title)
        c.retry(0); reqs[2].cb(needs(a)); flush()
        assertTrue(c.current[0].state is LookupState.Candidates)
    }

    @Test fun retryDropsOldResult() {
        files("Show.S01E02.mkv")
        c.retry(0)
        assertTrue(reqs[0].token.isCancelled)
        reqs[0].cb(needs(a)); flush()
        assertEquals(LookupState.Loading, c.current[0].state)
        reqs[1].cb(needs(b)); flush()
        assertEquals(listOf(b), (c.current[0].state as LookupState.Candidates).candidates)
    }

    @Test fun newFileListRejectsStaleResults() {
        files("Show.S01E02.mkv")
        files("Other.S01E01.mkv")
        assertTrue(reqs[0].token.isCancelled)
        reqs[0].cb(needs(a)); flush()
        assertEquals("Other.S01E01.mkv", c.current[0].name)
        assertEquals(LookupState.Loading, c.current[0].state)
    }

    @Test fun resultPostedBeforeFileListChangeIsRejected() {
        files("Show.S01E02.mkv")
        reqs[0].cb(needs(a)) // queued on the UI thread, not yet delivered
        files("Other.S01E01.mkv")
        flush()
        assertEquals(LookupState.Loading, c.current[0].state)
    }

    @Test fun restartAllClearsSelectionAndIgnoresOldResults() {
        files("Show.S01E02.mkv")
        reqs[0].cb(needs(a)); flush()
        c.select(0, a)
        c.restartAll()
        assertNull(c.current[0].selected)
        assertEquals(LookupState.Loading, c.current[0].state)
        assertEquals(2, reqs.size)
    }

    @Test fun cancelInFlightShowsRetryableCancelledAndIgnoresLateResult() {
        files("Show.S01E02.mkv")
        c.cancelInFlight()
        assertTrue(reqs[0].token.isCancelled)
        assertEquals(ErrorKind.CANCELLED, (c.current[0].state as LookupState.Failed).error.kind)
        reqs[0].cb(needs(a)); flush()
        assertTrue(c.current[0].state is LookupState.Failed)
        c.retry(0); assertEquals(LookupState.Loading, c.current[0].state)
    }

    @Test fun closeCancelsAndIgnoresEverything() {
        files("Show.S01E02.mkv")
        c.close()
        assertTrue(reqs[0].token.isCancelled)
        val n = changes
        reqs[0].cb(needs(a)); flush()
        c.retry(0); c.setFiles(listOf("x.mkv" to MediaHint("x")))
        assertEquals(n, changes); assertEquals(1, reqs.size)
    }

    @Test fun cancelledResultDoesNotOverwriteState() {
        files("Show.S01E02.mkv")
        reqs[0].cb(LookupResult.Failure(MetadataError(ErrorKind.CANCELLED, "Cancelled"))); flush()
        assertEquals(LookupState.Loading, c.current[0].state)
    }

    @Test fun inlineCallbackBeforeStartReturnsIsDelivered() {
        val c2 = PreviewController(
            startLookup = { _, cb -> cb(needs(a)); CancellationToken() },
            post = { it() }, onChange = {},
        )
        c2.setFiles(listOf("Show.S01E02.mkv" to FilenameParser.parse("Show.S01E02.mkv")))
        assertTrue(c2.current[0].state is LookupState.Candidates)
    }
}
