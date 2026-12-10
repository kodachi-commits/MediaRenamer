package com.mediarenamer.app

import com.mediarenamer.app.metadata.Candidate
import com.mediarenamer.app.storage.DirectoryStorage
import com.mediarenamer.app.storage.ItemState
import com.mediarenamer.app.storage.JournalBatch
import com.mediarenamer.app.storage.JournalItem
import com.mediarenamer.app.storage.JournalStore
import com.mediarenamer.app.storage.ListResult
import com.mediarenamer.app.storage.Operation
import com.mediarenamer.app.storage.RenameRequest
import com.mediarenamer.app.storage.RenameTransaction
import com.mediarenamer.app.storage.StorageEntry
import com.mediarenamer.app.storage.TxResult
import com.mediarenamer.app.storage.TxStatus
import java.util.Locale

enum class RowStatus { READY, UNCHANGED, NOT_SELECTED, NEEDS_METADATA, CONFLICT, BLOCKED }

/** One media file of the granted folder as shown to the user: original and proposed name plus reasons. */
data class PlanRow(
    val documentId: String,
    val originalName: String,
    val proposedName: String?,
    val status: RowStatus,
    val reasons: List<String>,
    /** Set for an associated subtitle: the document id of the video it follows. */
    val subtitleOf: String? = null,
)

/**
 * The exact, immutable batch the user is asked to confirm. Execution uses [requests] verbatim; it is
 * never re-planned. Any change of selection, preset, grant or folder listing discards it.
 */
data class Approval(
    val token: Long,
    val treeId: String,
    val directory: String,
    val requests: List<RenameRequest>,
) {
    val count: Int get() = requests.size
}

/** The exact undo the user is asked to confirm (reverse order, current name -> original name). */
data class UndoApproval(
    val token: Long,
    val batchId: String,
    val treeId: String,
    val directory: String,
    val steps: List<RenameRequest>,
) {
    val count: Int get() = steps.size
}

/** What the current folder listing says about an AMBIGUOUS journal item. */
data class Evidence(
    val originalNamePresent: Boolean,
    val requestedNamePresent: Boolean,
    /** Which claim the listing supports: true = applied/undone, false = not applied, null = no support. */
    val supports: Boolean?,
)

enum class Busy { LOADING, RENAMING, UNDOING, RESOLVING }

data class SessionState(
    val directory: String? = null,
    val treeId: String? = null,
    val grantOk: Boolean = false,
    val listingError: String? = null,
    val rows: List<PlanRow> = emptyList(),
    val preset: NamingPreset? = null,
    val approval: Approval? = null,
    val undoApproval: UndoApproval? = null,
    val busy: Busy? = null,
    val history: List<JournalBatch> = emptyList(),
    /** Journal files that could not be read; they block writes because their tree is unknown. */
    val unreadableJournals: List<String> = emptyList(),
    /** Non-empty when unresolved journal entries (or unreadable journals) forbid any new write. */
    val writeBlock: List<String> = emptyList(),
    val message: String? = null,
    /** Subtitles that look related to a video but were rejected as ambiguous; they are left untouched. */
    val subtitleNotes: List<String> = emptyList(),
) {
    val canRequestApproval: Boolean get() = busy == null && approval == null

    /** Number of files that would be renamed if the user reviewed now. */
    val readyCount: Int get() = rows.count { it.status == RowStatus.READY }

    /**
     * Why "Review rename" is unavailable, or null when it can be tapped. Mirrors the checks in
     * [RenameSession.requestApproval] (which stays authoritative) so the UI can explain a disabled button.
     */
    val reviewBlockedReason: String? get() = when {
        directory == null -> "Grant a folder first."
        busy != null -> "Working; wait for the current operation to finish."
        approval != null -> "A rename confirmation is already open."
        !grantOk -> "Folder permission is not available; grant the folder again."
        listingError != null -> "Folder listing is not available; refresh the folder."
        writeBlock.isNotEmpty() -> "Resolve earlier operations first: " + writeBlock.first()
        rows.any { it.status in setOf(RowStatus.CONFLICT, RowStatus.BLOCKED, RowStatus.NEEDS_METADATA) } ->
            "Fix or deselect ${rows.count { it.status in setOf(RowStatus.CONFLICT, RowStatus.BLOCKED, RowStatus.NEEDS_METADATA) }} blocked file(s) first."
        readyCount == 0 -> "Nothing to rename yet: choose a metadata match for at least one file (${rows.size} file(s) in folder)."
        else -> null
    }
}

/**
 * Orchestrates preview-approved rename, recovery and undo for ONE granted folder. Not thread-safe:
 * call it from the UI thread only. Storage and journal work runs through [background], which MUST
 * execute tasks strictly one at a time and in order (a process-wide single thread); results come back
 * through [post] on the UI thread. While a task is running every state-changing request is refused
 * (double tap, conflicting controls). Approvals live in memory only, so a restart can never replay
 * a mutation: after a restart the journal is reconciled by recovery, never by re-running a batch.
 */
class RenameSession(
    private val journal: JournalStore,
    private val background: (() -> Unit) -> Unit,
    private val post: (() -> Unit) -> Unit,
    private val onChange: (SessionState) -> Unit,
    private val newBatchId: () -> String,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private var storage: DirectoryStorage? = null
    private var grantGen = 0L
    private var tokenCounter = 0L
    private var listing: List<StorageEntry>? = null
    private var selections: Map<String, Candidate> = emptyMap()
    private var closed = false
    private var renameSubtitles = true
    private var lastNotes: List<String> = emptyList()
    private var st = SessionState()

    val state: SessionState get() = st

    // ---------- user intents ----------

    /** A (new) tree grant: invalidates everything, recovers interrupted journal entries, lists the folder. */
    fun load(newStorage: DirectoryStorage, directoryLabel: String) {
        if (closed) return
        if (st.busy != null) { say("Busy; try again when the current operation finishes"); return }
        storage = newStorage
        grantGen++
        listing = null
        update { it.copy(directory = directoryLabel, treeId = newStorage.treeId, grantOk = false, listingError = null, rows = emptyList(), approval = null, undoApproval = null) }
        runLoad(Busy.LOADING, "Folder loaded")
    }

    /** Re-reads the folder (and recovers interrupted entries). Discards approvals if anything changed. */
    fun refresh() {
        if (closed || storage == null) return
        if (st.busy != null) { say("Busy; try again when the current operation finishes"); return }
        runLoad(Busy.LOADING, "Folder refreshed")
    }

    /** Explicit metadata choices by document id. Any difference discards the approval. */
    fun setSelections(map: Map<String, Candidate>) {
        if (closed || map == selections) return
        selections = map
        invalidate()
    }

    fun setPreset(preset: NamingPreset?) {
        if (closed || preset == st.preset) return
        update { it.copy(preset = preset) }
        invalidate()
    }

    /** Whether associated .srt files are renamed with their video (default on). Any change discards the approval. */
    fun setRenameSubtitles(enabled: Boolean) {
        if (closed || enabled == renameSubtitles) return
        renameSubtitles = enabled
        invalidate()
    }

    /** Builds the exact batch to confirm. Returns false (with a message) when nothing safe can be proposed. */
    fun requestApproval(): Boolean {
        if (closed) return false
        val s = storage ?: return refuse("Choose a folder first")
        if (st.busy != null) return refuse("Busy")
        if (!st.grantOk) return refuse("Folder permission is not available")
        if (listing == null) return refuse("Folder listing is not available")
        if (st.writeBlock.isNotEmpty()) return refuse("Resolve earlier operations first: " + st.writeBlock.first())
        val bad = st.rows.filter { it.status in setOf(RowStatus.CONFLICT, RowStatus.BLOCKED, RowStatus.NEEDS_METADATA) }
        if (bad.isNotEmpty()) return refuse("Fix or deselect ${bad.size} blocked file(s) first")
        val ready = st.rows.filter { it.status == RowStatus.READY }
        if (ready.isEmpty()) return refuse("Nothing to rename")
        val a = Approval(++tokenCounter, s.treeId, st.directory ?: "", ready.map { RenameRequest(it.documentId, it.originalName, it.proposedName!!) })
        update { it.copy(approval = a, undoApproval = null, message = null) }
        return true
    }

    fun cancelApproval() { if (st.approval != null || st.undoApproval != null) update { it.copy(approval = null, undoApproval = null) } }

    /** Executes exactly [token]'s batch if it is still the current approval. */
    fun confirmApproval(token: Long) {
        if (closed) return
        val a = st.approval
        val s = storage
        if (st.busy != null) { say("Busy; ignored"); return }
        if (a == null || a.token != token || s == null || a.treeId != s.treeId) { say("Approval is no longer valid; review the preview again"); return }
        val gen = grantGen
        update { it.copy(approval = null, busy = Busy.RENAMING, message = null) }
        val batchId = newBatchId()
        background {
            val tx = RenameTransaction(s, journal, clock)
            val block = writeBlock(s)
            val result = if (block.isNotEmpty()) TxResult(TxStatus.BLOCKED, null, block)
            else tx.execute(batchId, a.requests)
            finish(s, gen, summarize("Rename", result))
        }
    }

    /** Asks to undo [batchId]; the user must confirm the returned steps. */
    fun requestUndo(batchId: String): Boolean {
        if (closed) return false
        val s = storage ?: return refuse("Choose a folder first")
        if (st.busy != null) return refuse("Busy")
        val b = st.history.firstOrNull { it.batchId == batchId } ?: return refuse("Unknown batch")
        if (b.treeId != s.treeId) return refuse("That batch belongs to a different folder")
        if (!st.grantOk) return refuse("Folder permission is not available")
        if (st.writeBlock.isNotEmpty()) return refuse("Resolve earlier operations first: " + st.writeBlock.first())
        val steps = b.items.filter { it.state == ItemState.APPLIED }.reversed()
            .map { RenameRequest(it.resultDocumentId ?: it.documentId, it.observedName ?: it.requestedName, it.originalName) }
        if (steps.isEmpty()) return refuse("Nothing to undo in that batch")
        update { it.copy(undoApproval = UndoApproval(++tokenCounter, batchId, s.treeId, st.directory ?: "", steps), approval = null, message = null) }
        return true
    }

    fun confirmUndo(token: Long) {
        if (closed) return
        val u = st.undoApproval
        val s = storage
        if (st.busy != null) { say("Busy; ignored"); return }
        if (u == null || u.token != token || s == null || u.treeId != s.treeId) { say("Undo approval is no longer valid"); return }
        val gen = grantGen
        update { it.copy(undoApproval = null, approval = null, busy = Busy.UNDOING, message = null) }
        background {
            val block = writeBlock(s)
            val result = if (block.isNotEmpty()) TxResult(TxStatus.BLOCKED, null, block)
            else RenameTransaction(s, journal, clock).undo(u.batchId)
            finish(s, gen, summarize("Undo", result))
        }
    }

    /** What the current listing shows for an AMBIGUOUS item; null if it is not ambiguous or no listing exists. */
    fun evidence(batchId: String, documentId: String): Evidence? {
        val item = ambiguous(batchId, documentId) ?: return null
        val names = listing?.map { it.name }?.toSet() ?: return null
        val orig = item.originalName in names
        val req = item.requestedName in names
        val rename = item.operation == Operation.RENAME
        val supports = when {
            orig && !req -> !rename // original back => rename not applied / undo applied
            req && !orig -> rename
            else -> null
        }
        return Evidence(orig, req, supports)
    }

    /**
     * Records the user's decision for one AMBIGUOUS item ([applied]: the rename/undo really happened).
     * Refused unless the current listing supports exactly that claim. Never retries anything.
     */
    fun resolveAmbiguous(batchId: String, documentId: String, applied: Boolean) {
        if (closed) return
        val s = storage ?: return
        if (st.busy != null) { say("Busy; ignored"); return }
        val ev = evidence(batchId, documentId) ?: run { say("No ambiguous item to resolve (refresh the folder first)"); return }
        if (ev.supports != applied) { say("The folder listing does not support that answer; nothing recorded"); return }
        val gen = grantGen
        update { it.copy(busy = Busy.RESOLVING, message = null) }
        background {
            val r = RenameTransaction(s, journal, clock).confirm(batchId, documentId, applied)
            finish(s, gen, if (r.status == TxStatus.COMPLETED) "Decision recorded" else summarize("Resolve", r))
        }
    }

    fun close() { closed = true }

    // ---------- internals ----------

    private fun runLoad(kind: Busy, doneMsg: String) {
        val s = storage ?: return
        val gen = grantGen
        update { it.copy(busy = kind, message = null) }
        background {
            val recovered = recoverInterrupted(s)
            val list = if (s.hasGrant()) s.listChildren() else null
            val snap = readJournal()
            post {
                if (closed || gen != grantGen) return@post
                listing = (list as? ListResult.Ok)?.children
                val err = when {
                    list == null -> "Folder permission is no longer granted"
                    list is ListResult.Failed -> "Folder listing failed (${list.kind}): ${list.message}"
                    else -> null
                }
                applySnapshot(s, snap)
                update { it.copy(grantOk = list != null, listingError = err, busy = null,
                    message = recovered ?: err ?: doneMsg) }
                replan(forceInvalidate = true)
            }
        }
    }

    /** Runs on the background thread: reconciles interrupted journal entries of this tree without retrying. */
    private fun recoverInterrupted(s: DirectoryStorage): String? {
        if (!s.hasGrant()) return null
        var n = 0
        for (id in journal.listBatchIds()) {
            val b = try { journal.load(id) } catch (e: Exception) { null } ?: continue
            if (b.treeId != s.treeId) continue
            if (b.items.none { it.state == ItemState.PENDING || it.state == ItemState.UNDOING || it.state == ItemState.QUEUED }) continue
            RenameTransaction(s, journal, clock).recover(id); n++
        }
        return if (n > 0) "Recovered $n interrupted batch(es) from the journal; nothing was retried" else null
    }

    private class Snapshot(val batches: List<JournalBatch>, val unreadable: List<String>)

    private fun readJournal(): Snapshot {
        val ok = ArrayList<JournalBatch>(); val bad = ArrayList<String>()
        for (id in journal.listBatchIds()) {
            try { journal.load(id)?.let { ok += it } } catch (e: Exception) { bad += id }
        }
        return Snapshot(ok.sortedBy { it.createdAtMillis }, bad)
    }

    /** Background-thread check run immediately before any write. Empty = writes allowed. */
    private fun writeBlock(s: DirectoryStorage): List<String> = blockReasons(readJournal(), s.treeId)

    private fun blockReasons(snap: Snapshot, treeId: String): List<String> {
        val r = ArrayList<String>()
        snap.unreadable.forEach { r += "Journal $it is unreadable" }
        snap.batches.filter { it.treeId == treeId }.forEach { b ->
            val n = b.items.count { it.unresolved }
            if (n > 0) r += "Batch ${b.batchId} has $n unresolved entr${if (n == 1) "y" else "ies"}"
        }
        return r
    }

    private fun applySnapshot(s: DirectoryStorage, snap: Snapshot) {
        update { it.copy(history = snap.batches, unreadableJournals = snap.unreadable, writeBlock = blockReasons(snap, s.treeId)) }
    }

    /** Background task epilogue: re-read journal + listing, then publish on the UI thread. */
    private fun finish(s: DirectoryStorage, gen: Long, msg: String) {
        val list = if (s.hasGrant()) s.listChildren() else null
        val snap = readJournal()
        post {
            if (closed) return@post
            applySnapshot(s, snap)
            update { it.copy(busy = null, message = msg) }
            if (gen == grantGen) {
                val changed = (list as? ListResult.Ok)?.children != listing
                listing = (list as? ListResult.Ok)?.children
                update { it.copy(grantOk = list != null, listingError = if (list is ListResult.Failed) "Folder listing failed (${list.kind})" else null) }
                replan(forceInvalidate = changed)
            }
        }
    }

    private fun summarize(what: String, r: TxResult): String {
        val items = r.batch?.items.orEmpty()
        val detail = if (items.isEmpty()) "" else " (" + ItemState.values().filter { k -> items.any { it.state == k } }
            .joinToString(", ") { k -> "${items.count { it.state == k }} ${k.name.lowercase(Locale.ROOT)}" } + ")"
        val why = r.messages.takeIf { it.isNotEmpty() }?.joinToString("; ")?.let { ": $it" } ?: ""
        return when (r.status) {
            TxStatus.COMPLETED -> "$what completed$detail"
            TxStatus.BLOCKED -> "$what blocked, nothing changed$why"
            TxStatus.STOPPED -> "$what stopped early$detail$why. The journal is kept."
            TxStatus.JOURNAL_FAILURE -> "$what stopped: journal problem$why"
        }
    }

    private fun ambiguous(batchId: String, documentId: String): JournalItem? =
        st.history.firstOrNull { it.batchId == batchId }?.items
            ?.firstOrNull { it.documentId == documentId && it.state == ItemState.AMBIGUOUS }

    private fun invalidate() {
        if (st.approval != null || st.undoApproval != null) {
            update { it.copy(approval = null, undoApproval = null, message = "Selection changed: approval discarded, review again") }
        }
        replan(forceInvalidate = false)
    }

    /** Recomputes rows from listing + selections + preset. Discards approvals when the listing changed. */
    private fun replan(forceInvalidate: Boolean) {
        val l = listing
        val rows = if (l == null || !st.grantOk) emptyList() else buildRows(l)
        val approvalStale = st.approval != null && (forceInvalidate || st.approval!!.requests.map { it.documentId to it.requestedName } !=
            rows.filter { it.status == RowStatus.READY }.map { it.documentId to it.proposedName })
        update {
            it.copy(rows = rows, subtitleNotes = lastNotes, approval = if (approvalStale) null else it.approval,
                undoApproval = if (forceInvalidate) null else it.undoApproval,
                message = if (approvalStale && it.message == null) "Folder changed: approval discarded, review again" else it.message)
        }
    }

    private fun buildRows(all: List<StorageEntry>): List<PlanRow> {
        val videoRows = buildVideoRows(all)
        if (!renameSubtitles) { lastNotes = emptyList(); return videoRows }
        return withSubtitles(all, videoRows)
    }

    /** Adds one row per unambiguously associated .srt after its video (only for videos that will be renamed). */
    private fun withSubtitles(all: List<StorageEntry>, videoRows: List<PlanRow>): List<PlanRow> {
        val files = all.filter { !it.isDirectory }
        val assoc = SubtitleMatcher.associate(
            videoRows.map { it.documentId to it.originalName },
            files.map { it.documentId to it.name },
        )
        val ready = videoRows.filter { it.status == RowStatus.READY }.map { it.documentId }.toSet()
        lastNotes = assoc.ambiguous.map { "${it.name}: left untouched, ${it.reason}" }
        val siblingCount = HashMap<String, Int>()
        all.forEach { siblingCount.merge(RenamePlanner.collisionKey(it.name), 1, Int::plus) }
        val subs = videoRows.filter { it.documentId in ready }.associate { v ->
            val vp = v.proposedName!!
            val ext = vp.lastIndexOf('.').let { i -> if (i > 0) vp.substring(i) else "" }
            v.documentId to assoc.matches[v.documentId].orEmpty().map { m -> m to (vp.removeSuffix(ext) + m.suffix + m.extension) }
        }
        // Every target the batch would create (videos and subtitles), to catch duplicates.
        val targetCount = HashMap<String, Int>()
        videoRows.filter { it.documentId in ready }.forEach { targetCount.merge(RenamePlanner.collisionKey(it.proposedName!!), 1, Int::plus) }
        subs.values.flatten().forEach { (_, t) -> targetCount.merge(RenamePlanner.collisionKey(t), 1, Int::plus) }
        val out = ArrayList<PlanRow>()
        for (v in videoRows) {
            out += v
            for ((m, target) in subs[v.documentId].orEmpty()) {
                if (target == m.name) continue
                val key = RenamePlanner.collisionKey(target)
                val reasons = ArrayList<String>()
                var status = RowStatus.READY
                if (key == RenamePlanner.collisionKey(m.name)) {
                    status = RowStatus.BLOCKED; reasons += "Case-only rename is blocked: storage providers handle it inconsistently"
                } else {
                    if ((siblingCount[key] ?: 0) > 0) { status = RowStatus.CONFLICT; reasons += "A file with this name (ignoring case) already exists" }
                    if ((targetCount[key] ?: 0) > 1) { status = RowStatus.CONFLICT; reasons += "Another file would get the same name" }
                    if (target.toByteArray(Charsets.UTF_8).size > RenamePlanner.MAX_NAME_BYTES) { status = RowStatus.BLOCKED; reasons += "Subtitle name would be too long" }
                }
                out += PlanRow(m.documentId, m.name, target, status, reasons, subtitleOf = v.documentId)
            }
        }
        return out
    }

    private fun buildVideoRows(all: List<StorageEntry>): List<PlanRow> {
        val media = all.filter { !it.isDirectory && isMedia(it.name) }
        val items = media.map { PlanItem(it.documentId, it.name, selections[it.documentId], selections.containsKey(it.documentId), st.preset) }
        val plan = RenamePlanner.plan(items, all.map { it.name })
        return plan.map { p ->
            when {
                p.state == PlanState.SKIPPED -> PlanRow(p.id, p.originalName, null, RowStatus.NOT_SELECTED, listOf("No metadata selected"))
                p.state == PlanState.UNMATCHED -> PlanRow(p.id, p.originalName, null, RowStatus.NEEDS_METADATA, p.reasons)
                p.state == PlanState.READY && p.caseOnly -> PlanRow(p.id, p.originalName, p.proposedName, RowStatus.BLOCKED,
                    listOf("Case-only rename is blocked: storage providers handle it inconsistently"))
                p.state == PlanState.READY -> PlanRow(p.id, p.originalName, p.proposedName, RowStatus.READY, emptyList())
                p.state == PlanState.UNCHANGED -> PlanRow(p.id, p.originalName, p.proposedName, RowStatus.UNCHANGED, listOf("Already has this name"))
                p.state == PlanState.CONFLICT -> PlanRow(p.id, p.originalName, p.proposedName, RowStatus.CONFLICT, p.reasons)
                else -> PlanRow(p.id, p.originalName, p.proposedName, RowStatus.BLOCKED, p.reasons)
            }
        }
    }

    private fun isMedia(name: String): Boolean =
        name.substringAfterLast('.', "").lowercase(Locale.ROOT) in MEDIA_EXT

    private fun refuse(msg: String): Boolean { say(msg); return false }
    private fun say(msg: String) = update { it.copy(message = msg) }
    private fun update(f: (SessionState) -> SessionState) { st = f(st); onChange(st) }

    companion object {
        val MEDIA_EXT = setOf("mkv", "mp4", "m4v", "avi", "mov", "wmv", "ts", "mpg", "mpeg", "webm", "flv")
    }
}
