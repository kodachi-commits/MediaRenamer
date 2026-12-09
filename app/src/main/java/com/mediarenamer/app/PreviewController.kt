package com.mediarenamer.app

import com.mediarenamer.app.metadata.*

/** Lookup state of one previewed file. The local filename hint is kept in [PreviewEntry] in every state. */
sealed class LookupState {
    object Loading : LookupState()
    object NoMatch : LookupState()
    data class Failed(val error: MetadataError) : LookupState()
    /** Candidates to choose from. [suggested] is only a highlight; it is never selected for the user. */
    data class Candidates(val candidates: List<Candidate>, val suggested: Candidate?) : LookupState()
}

data class PreviewEntry(
    val id: Int,
    val name: String,
    val hint: MediaHint,
    val state: LookupState,
    /** Set only by an explicit user action. */
    val selected: Candidate? = null,
)

/**
 * Read-only preview state machine. Not thread-safe: call from one thread (the UI thread).
 * Lookups run on a background thread via [startLookup]; their callbacks are marshalled back with
 * [post] and are dropped unless they belong to the file's current request (stale rejection).
 * Nothing here renames or touches files.
 */
class PreviewController(
    private val startLookup: (MediaHint, (LookupResult) -> Unit) -> CancellationToken,
    private val post: (() -> Unit) -> Unit,
    private val onChange: (List<PreviewEntry>) -> Unit,
) {
    private class Pending(val seq: Long, val token: CancellationToken)

    private var entries: List<PreviewEntry> = emptyList()
    private val pending = HashMap<Int, Pending>()
    private var seqCounter = 0L
    private var generation = 0L
    private var closed = false

    val current: List<PreviewEntry> get() = entries

    /** Replaces the list; every request from the previous list is cancelled and ignored. */
    fun setFiles(files: List<Pair<String, MediaHint>>) {
        if (closed) return
        cancelAll()
        generation++
        entries = files.mapIndexed { i, (n, h) -> PreviewEntry(i, n, h, LookupState.Loading) }
        entries.forEach { start(it.id) }
        onChange(entries)
    }

    fun retry(id: Int) {
        if (closed || entry(id) == null) return
        update(id) { it.copy(state = LookupState.Loading, selected = null) }
        start(id)
        onChange(entries)
    }

    /** Applies a new lookup configuration (e.g. TMDB key changed): restarts all lookups, clears selections. */
    fun restartAll() {
        if (closed) return
        cancelAll()
        entries = entries.map { it.copy(state = LookupState.Loading, selected = null) }
        entries.forEach { start(it.id) }
        onChange(entries)
    }

    /** Explicit user choice; only candidates currently offered for that file are accepted. */
    fun select(id: Int, candidate: Candidate?) {
        if (closed) return
        val e = entry(id) ?: return
        if (candidate != null) {
            val offered = (e.state as? LookupState.Candidates)?.candidates ?: return
            if (candidate !in offered) return
        }
        cancel(id)
        update(id) { it.copy(selected = candidate) }
        onChange(entries)
    }

    /** Lifecycle pause: cancels running lookups; those files show a cancelled error and can be retried. */
    fun cancelInFlight() {
        if (closed || pending.isEmpty()) return
        val ids = pending.keys.toSet()
        cancelAll()
        entries = entries.map {
            if (it.id in ids) it.copy(state = LookupState.Failed(MetadataError(ErrorKind.CANCELLED, "Cancelled"))) else it
        }
        onChange(entries)
    }

    /** Lifecycle end: cancels everything; later callbacks are ignored. */
    fun close() {
        closed = true
        cancelAll()
    }

    private fun start(id: Int) {
        cancel(id)
        val e = entry(id) ?: return
        val seq = ++seqCounter
        val gen = generation
        // The callback may fire before startLookup returns, so register the sequence first.
        val holder = CancellationToken()
        pending[id] = Pending(seq, holder)
        val real = startLookup(e.hint) { result -> post { deliver(id, seq, gen, result) } }
        holder.onCancel { real.cancel() }
    }

    private fun deliver(id: Int, seq: Long, gen: Long, result: LookupResult) {
        if (closed || gen != generation) return
        val p = pending[id] ?: return
        if (p.seq != seq) return
        pending.remove(id)
        val state = when (result) {
            is LookupResult.Failure ->
                if (result.error.kind == ErrorKind.CANCELLED) return else LookupState.Failed(result.error)
            is LookupResult.Success -> when (val o = result.outcome) {
                CandidateMatcher.Outcome.NoMatch -> LookupState.NoMatch
                is CandidateMatcher.Outcome.Preferred -> LookupState.Candidates(listOf(o.candidate) + o.others, o.candidate)
                is CandidateMatcher.Outcome.NeedsSelection -> LookupState.Candidates(o.candidates, null)
            }
        }
        update(id) { it.copy(state = state, selected = null) }
        onChange(entries)
    }

    private fun entry(id: Int) = entries.firstOrNull { it.id == id }
    private fun update(id: Int, f: (PreviewEntry) -> PreviewEntry) { entries = entries.map { if (it.id == id) f(it) else it } }
    private fun cancel(id: Int) { pending.remove(id)?.token?.cancel() }
    private fun cancelAll() { pending.values.forEach { it.token.cancel() }; pending.clear() }
}
