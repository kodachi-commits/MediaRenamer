package com.mediarenamer.app.storage

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * QUEUED: recorded, not yet attempted. PENDING: intent persisted, the mutation may or may not have
 * happened. APPLIED/FAILED: verified outcome. AMBIGUOUS: could not be verified; needs explicit user
 * confirmation. UNDOING: undo intent persisted. UNDONE: undo verified.
 */
enum class ItemState { QUEUED, PENDING, APPLIED, FAILED, AMBIGUOUS, UNDOING, UNDONE }

enum class Operation { RENAME, UNDO }

data class JournalItem(
    val documentId: String,
    val originalName: String,
    val requestedName: String,
    val state: ItemState = ItemState.QUEUED,
    /** Document id/URI the provider returned after a verified rename (may differ from [documentId]). */
    val resultDocumentId: String? = null,
    val resultUri: String? = null,
    val observedName: String? = null,
    val error: String? = null,
    /** The operation that was in flight when the state became PENDING/UNDOING/AMBIGUOUS. */
    val operation: Operation = Operation.RENAME,
) {
    /** Needs reconciliation or the user before anything else may happen to the batch. */
    val unresolved: Boolean
        get() = state == ItemState.QUEUED || state == ItemState.PENDING ||
            state == ItemState.AMBIGUOUS || state == ItemState.UNDOING
}

data class JournalBatch(
    val batchId: String,
    val treeId: String,
    val items: List<JournalItem>,
    val createdAtMillis: Long,
)

class JournalWriteException(message: String, cause: Throwable? = null) : IOException(message, cause)

interface JournalStore {
    /** Durably replaces the stored batch or throws [JournalWriteException]. */
    fun save(batch: JournalBatch)
    fun load(batchId: String): JournalBatch?
    fun listBatchIds(): List<String>
}

/**
 * App-private journal: one JSON file per batch, written to a temp file, fsynced, then atomically
 * moved into place. Never deletes or evicts batches. Holds only file names and opaque ids
 * (no keys, tokens or file contents).
 */
class FileJournalStore(private val dir: File) : JournalStore {
    override fun save(batch: JournalBatch) {
        requireSafeId(batch.batchId)
        try {
            if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Cannot create journal directory")
            val tmp = File(dir, "${batch.batchId}.json.tmp")
            FileOutputStream(tmp).use { out ->
                out.write(encode(batch).toString().toByteArray(Charsets.UTF_8))
                out.flush()
                out.fd.sync()
            }
            Files.move(tmp.toPath(), fileFor(batch.batchId).toPath(), StandardCopyOption.ATOMIC_MOVE)
        } catch (e: IOException) {
            throw JournalWriteException("Journal write failed", e)
        } catch (e: UnsupportedOperationException) {
            throw JournalWriteException("Atomic journal write not supported", e)
        }
    }

    override fun load(batchId: String): JournalBatch? {
        requireSafeId(batchId)
        val f = fileFor(batchId)
        if (!f.isFile) return null
        return decode(JSONObject(f.readText(Charsets.UTF_8)))
    }

    override fun listBatchIds(): List<String> =
        dir.listFiles { f -> f.isFile && f.name.endsWith(".json") }
            ?.map { it.name.removeSuffix(".json") }?.sorted() ?: emptyList()

    private fun fileFor(id: String) = File(dir, "$id.json")

    companion object {
        private val SAFE_ID = Regex("[A-Za-z0-9_-]{1,64}")
        fun requireSafeId(id: String) = require(SAFE_ID.matches(id)) { "Unsafe batch id" }

        fun encode(b: JournalBatch): JSONObject = JSONObject()
            .put("version", 1).put("batchId", b.batchId).put("treeId", b.treeId)
            .put("createdAtMillis", b.createdAtMillis)
            .put("items", JSONArray().also { arr ->
                b.items.forEach { i ->
                    arr.put(
                        JSONObject().put("documentId", i.documentId).put("originalName", i.originalName)
                            .put("requestedName", i.requestedName).put("state", i.state.name)
                            .put("operation", i.operation.name)
                            .put("resultDocumentId", i.resultDocumentId ?: JSONObject.NULL)
                            .put("resultUri", i.resultUri ?: JSONObject.NULL)
                            .put("observedName", i.observedName ?: JSONObject.NULL)
                            .put("error", i.error ?: JSONObject.NULL),
                    )
                }
            })

        fun decode(o: JSONObject): JournalBatch {
            fun JSONObject.str(k: String): String? = if (isNull(k)) null else getString(k)
            val arr = o.getJSONArray("items")
            return JournalBatch(
                o.getString("batchId"), o.getString("treeId"),
                (0 until arr.length()).map { n ->
                    val i = arr.getJSONObject(n)
                    JournalItem(
                        i.getString("documentId"), i.getString("originalName"), i.getString("requestedName"),
                        ItemState.valueOf(i.getString("state")), i.str("resultDocumentId"), i.str("resultUri"),
                        i.str("observedName"), i.str("error"), Operation.valueOf(i.getString("operation")),
                    )
                },
                o.getLong("createdAtMillis"),
            )
        }
    }
}
