package com.mediarenamer.app.storage

import java.util.Locale

/** A requested rename: [documentId] from [originalName] to [requestedName]. */
data class RenameRequest(val documentId: String, val originalName: String, val requestedName: String)

enum class TxStatus {
    /** Every item verified. */
    COMPLETED,
    /** Nothing was changed; see [TxResult.messages]. */
    BLOCKED,
    /** Stopped after a failure or uncertainty; see item states. */
    STOPPED,
    /** The journal could not be written; no further mutation was attempted. */
    JOURNAL_FAILURE,
}

data class TxResult(val status: TxStatus, val batch: JournalBatch?, val messages: List<String> = emptyList())

private fun key(name: String) = name.lowercase(Locale.ROOT)

private sealed class Verdict {
    data class Moved(val entry: StorageEntry) : Verdict()
    object NotMoved : Verdict()
    object Unknown : Verdict()
}

/**
 * Rename and undo over a [DirectoryStorage] with a durable [JournalStore]. Nothing here deletes or
 * overwrites: a target name that exists (case-insensitively) always blocks. Uncertainty stops the
 * run and is never retried automatically.
 */
class RenameTransaction(
    private val storage: DirectoryStorage,
    private val journal: JournalStore,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    // ---------- preflight ----------

    /** Fresh, fail-closed check of [requests] (all must still be renameable now). Returns reasons; empty = OK. */
    fun preflight(requests: List<RenameRequest>): List<String> = check(requests, forUndo = null)

    private fun check(requests: List<RenameRequest>, forUndo: Map<String, String>?): List<String> {
        if (!storage.hasGrant()) return listOf("Directory permission is no longer granted")
        val children = when (val l = storage.listChildren()) {
            is ListResult.Failed -> return listOf("Folder listing failed (${l.kind}): ${l.message}")
            is ListResult.Ok -> l.children
        }
        val reasons = ArrayList<String>()
        if (children.map { it.documentId }.toSet().size != children.size) {
            return listOf("Folder listing has duplicate document identities")
        }
        val ids = HashSet<String>()
        val targets = HashSet<String>()
        for (r in requests) {
            val label = r.originalName
            if (!ids.add(r.documentId)) reasons += "$label: listed twice"
            if (!validName(r.requestedName)) { reasons += "$label: invalid target name"; continue }
            if (key(r.requestedName) == key(r.originalName)) {
                reasons += "$label: unchanged or case-only renames are not supported"; continue
            }
            if (!targets.add(key(r.requestedName))) reasons += "$label: another item has the same target"
            // forUndo maps documentId -> the name the file must currently have.
            val expected = forUndo?.get(r.documentId) ?: r.originalName
            val e = children.firstOrNull { it.documentId == r.documentId }
            when {
                e == null -> reasons += "$label: not found in the granted folder"
                e.isDirectory -> reasons += "$label: is a folder"
                e.name != expected -> reasons += "$label: name changed since planning"
                e.canRename != true -> reasons += "$label: provider does not report rename support"
            }
            children.firstOrNull { key(it.name) == key(r.requestedName) && it.documentId != r.documentId }
                ?.let { reasons += "$label: target name already exists" }
        }
        return reasons
    }

    // ---------- rename ----------

    fun execute(batchId: String, requests: List<RenameRequest>): TxResult {
        FileJournalStore.requireSafeId(batchId)
        if (requests.isEmpty()) return TxResult(TxStatus.BLOCKED, null, listOf("Nothing to rename"))
        if (journal.load(batchId) != null) return TxResult(TxStatus.BLOCKED, null, listOf("Batch id already used"))
        val pre = preflight(requests)
        if (pre.isNotEmpty()) return TxResult(TxStatus.BLOCKED, null, pre)

        var batch = JournalBatch(batchId, storage.treeId, requests.map {
            JournalItem(it.documentId, it.originalName, it.requestedName)
        }, clock())
        try { journal.save(batch) } catch (e: JournalWriteException) {
            return TxResult(TxStatus.JOURNAL_FAILURE, null, listOf("Journal not writable; nothing changed"))
        }

        for (idx in batch.items.indices) {
            val item = batch.items[idx]
            val req = RenameRequest(item.documentId, item.originalName, item.requestedName)
            val fresh = check(listOf(req), null)
            if (fresh.isNotEmpty()) {
                return stop(batch, idx, fresh.joinToString("; "))
            }
            batch = replace(batch, idx, item.copy(state = ItemState.PENDING, operation = Operation.RENAME))
            try { journal.save(batch) } catch (e: JournalWriteException) {
                return TxResult(TxStatus.JOURNAL_FAILURE, batch, listOf("Journal write failed before rename; item not attempted"))
            }
            val outcome = storage.rename(item.documentId, item.requestedName)
            val extraId = (outcome as? RenameOutcome.Success)?.documentId
            val verdict = verdict(setOf(item.documentId) + listOfNotNull(extraId), item.originalName, item.requestedName)
            val done = when (verdict) {
                is Verdict.Moved -> batch.items[idx].copy(
                    state = ItemState.APPLIED, resultDocumentId = verdict.entry.documentId,
                    resultUri = verdict.entry.uri, observedName = verdict.entry.name, error = null,
                )
                Verdict.NotMoved -> batch.items[idx].copy(
                    state = ItemState.FAILED, error = (outcome as? RenameOutcome.Unknown)?.message ?: "Provider reported success but file was not renamed",
                )
                Verdict.Unknown -> batch.items[idx].copy(
                    state = ItemState.AMBIGUOUS, error = "Result could not be verified (provider changed name/URI or listing failed)",
                )
            }
            batch = replace(batch, idx, done)
            try { journal.save(batch) } catch (e: JournalWriteException) {
                return TxResult(TxStatus.JOURNAL_FAILURE, batch, listOf("Journal write failed after rename; will be reconciled on recovery"))
            }
            if (done.state != ItemState.APPLIED) return stop(batch, idx + 1, "Not attempted: earlier item did not succeed")
        }
        return TxResult(TxStatus.COMPLETED, batch)
    }

    // ---------- recovery ----------

    /**
     * After a crash or restart: resolves PENDING/UNDOING items from a fresh provider listing. Never
     * repeats a mutation. Anything unverifiable becomes AMBIGUOUS and needs [confirm].
     */
    fun recover(batchId: String): TxResult {
        var batch = journal.load(batchId) ?: return TxResult(TxStatus.BLOCKED, null, listOf("Unknown batch"))
        if (batch.treeId != storage.treeId) return TxResult(TxStatus.BLOCKED, batch, listOf("Batch belongs to a different folder grant"))
        for (idx in batch.items.indices) {
            val item = batch.items[idx]
            val updated = when (item.state) {
                ItemState.PENDING -> when (val v = verdict(setOf(item.documentId), item.originalName, item.requestedName)) {
                    is Verdict.Moved -> item.copy(state = ItemState.APPLIED, resultDocumentId = v.entry.documentId,
                        resultUri = v.entry.uri, observedName = v.entry.name, error = null)
                    Verdict.NotMoved -> item.copy(state = ItemState.FAILED, error = "Rename not applied (verified after interruption)")
                    Verdict.Unknown -> item.copy(state = ItemState.AMBIGUOUS, error = "Interrupted; outcome unverifiable")
                }
                ItemState.UNDOING -> {
                    val cur = item.observedName ?: item.requestedName
                    val ids = setOfNotNull(item.documentId, item.resultDocumentId)
                    when (val v = verdict(ids, cur, item.originalName)) {
                        is Verdict.Moved -> item.copy(state = ItemState.UNDONE, resultDocumentId = v.entry.documentId,
                            resultUri = v.entry.uri, observedName = v.entry.name, error = null)
                        Verdict.NotMoved -> item.copy(state = ItemState.APPLIED, error = "Undo not applied (verified after interruption)")
                        Verdict.Unknown -> item.copy(state = ItemState.AMBIGUOUS, operation = Operation.UNDO, error = "Interrupted undo; outcome unverifiable")
                    }
                }
                ItemState.QUEUED -> item.copy(state = ItemState.FAILED, error = "Not attempted before interruption")
                else -> item
            }
            if (updated != item) batch = replace(batch, idx, updated)
        }
        try { journal.save(batch) } catch (e: JournalWriteException) {
            return TxResult(TxStatus.JOURNAL_FAILURE, batch, listOf("Recovered state could not be saved"))
        }
        return TxResult(if (batch.items.any { it.unresolved }) TxStatus.STOPPED else TxStatus.COMPLETED, batch)
    }

    /**
     * Explicit user decision for one AMBIGUOUS item: [applied] says whether the rename (or undo, per
     * the item's [Operation]) really took effect. The journal records the decision; nothing is retried.
     */
    fun confirm(batchId: String, documentId: String, applied: Boolean): TxResult {
        val batch = journal.load(batchId) ?: return TxResult(TxStatus.BLOCKED, null, listOf("Unknown batch"))
        val idx = batch.items.indexOfFirst { it.documentId == documentId && it.state == ItemState.AMBIGUOUS }
        if (idx < 0) return TxResult(TxStatus.BLOCKED, batch, listOf("No ambiguous item with that id"))
        val item = batch.items[idx]
        val note = "Confirmed by user"
        val updated = when {
            item.operation == Operation.RENAME && applied -> item.copy(state = ItemState.APPLIED, error = note,
                resultDocumentId = item.resultDocumentId ?: item.documentId, observedName = item.observedName ?: item.requestedName)
            item.operation == Operation.RENAME -> item.copy(state = ItemState.FAILED, error = "$note: not applied")
            applied -> item.copy(state = ItemState.UNDONE, error = note, observedName = item.originalName)
            else -> item.copy(state = ItemState.APPLIED, error = "$note: undo not applied")
        }
        val next = replace(batch, idx, updated)
        return try { journal.save(next); TxResult(TxStatus.COMPLETED, next) } catch (e: JournalWriteException) {
            TxResult(TxStatus.JOURNAL_FAILURE, batch, listOf("Confirmation could not be saved"))
        }
    }

    // ---------- undo ----------

    /** Undoes APPLIED items in reverse order, re-checking collisions freshly before each one. */
    fun undo(batchId: String): TxResult {
        var batch = journal.load(batchId) ?: return TxResult(TxStatus.BLOCKED, null, listOf("Unknown batch"))
        if (batch.treeId != storage.treeId) return TxResult(TxStatus.BLOCKED, batch, listOf("Batch belongs to a different folder grant"))
        if (batch.items.any { it.unresolved }) {
            return TxResult(TxStatus.BLOCKED, batch, listOf("Unresolved entries: recover and confirm them first"))
        }
        for (idx in batch.items.indices.reversed()) {
            val item = batch.items[idx]
            if (item.state != ItemState.APPLIED) continue
            val curName = item.observedName ?: item.requestedName
            val curId = item.resultDocumentId ?: item.documentId
            // Reverse: curName -> originalName on the document currently holding it.
            val problems = check(listOf(RenameRequest(curId, curName, item.originalName)), mapOf(curId to curName))
            if (problems.isNotEmpty()) {
                batch = replace(batch, idx, item.copy(error = "Undo blocked: " + problems.joinToString("; ")))
                saveQuietly(batch)
                return TxResult(TxStatus.STOPPED, batch, problems)
            }
            batch = replace(batch, idx, item.copy(state = ItemState.UNDOING, operation = Operation.UNDO, error = null))
            try { journal.save(batch) } catch (e: JournalWriteException) {
                return TxResult(TxStatus.JOURNAL_FAILURE, batch, listOf("Journal write failed before undo; item not attempted"))
            }
            val outcome = storage.rename(curId, item.originalName)
            val ids = setOf(curId) + listOfNotNull((outcome as? RenameOutcome.Success)?.documentId)
            val done = when (val v = verdict(ids, curName, item.originalName)) {
                is Verdict.Moved -> batch.items[idx].copy(state = ItemState.UNDONE, resultDocumentId = v.entry.documentId,
                    resultUri = v.entry.uri, observedName = v.entry.name, error = null)
                Verdict.NotMoved -> batch.items[idx].copy(state = ItemState.APPLIED, error = "Undo not applied")
                Verdict.Unknown -> batch.items[idx].copy(state = ItemState.AMBIGUOUS, operation = Operation.UNDO,
                    error = "Undo result could not be verified")
            }
            batch = replace(batch, idx, done)
            try { journal.save(batch) } catch (e: JournalWriteException) {
                return TxResult(TxStatus.JOURNAL_FAILURE, batch, listOf("Journal write failed after undo; reconcile on recovery"))
            }
            if (done.state != ItemState.UNDONE) return TxResult(TxStatus.STOPPED, batch, listOf("Undo stopped"))
        }
        return TxResult(TxStatus.COMPLETED, batch)
    }

    // ---------- helpers ----------

    /** Classifies a from->to rename of one of [ids] using a fresh listing. */
    private fun verdict(ids: Set<String>, from: String, to: String): Verdict {
        val children = when (val l = storage.listChildren()) {
            is ListResult.Failed -> return Verdict.Unknown
            is ListResult.Ok -> l.children
        }
        if (children.map { it.documentId }.toSet().size != children.size) return Verdict.Unknown
        val atTo = children.filter { key(it.name) == key(to) }
        val atFrom = children.filter { key(it.name) == key(from) }
        val moved = atTo.singleOrNull()
        if (moved != null && moved.name == to && moved.documentId in ids && atFrom.isEmpty()) return Verdict.Moved(moved)
        val still = children.filter { it.documentId in ids }
        if (still.size == 1 && still[0].name == from) return Verdict.NotMoved
        return Verdict.Unknown
    }

    private fun replace(b: JournalBatch, idx: Int, item: JournalItem) =
        b.copy(items = b.items.toMutableList().also { it[idx] = item })

    private fun saveQuietly(b: JournalBatch) { try { journal.save(b) } catch (_: JournalWriteException) {} }

    /** Marks QUEUED items from [from] on as not attempted (first one gets [firstMsg]) and saves best-effort. */
    private fun stop(b: JournalBatch, from: Int, firstMsg: String): TxResult {
        var batch = b
        for (i in from until batch.items.size) {
            if (batch.items[i].state != ItemState.QUEUED && batch.items[i].state != ItemState.PENDING) continue
            val msg = if (i == from) firstMsg else "Not attempted: earlier item did not succeed"
            batch = replace(batch, i, batch.items[i].copy(state = ItemState.FAILED, error = msg))
        }
        saveQuietly(batch)
        return TxResult(TxStatus.STOPPED, batch, listOf(firstMsg))
    }

    private fun validName(n: String) =
        n.isNotEmpty() && n != "." && n != ".." && n.none { it == '/' || it == '\\' || it.code < 0x20 || it == '\u007f' } &&
            n.toByteArray(Charsets.UTF_8).size <= 255
}
