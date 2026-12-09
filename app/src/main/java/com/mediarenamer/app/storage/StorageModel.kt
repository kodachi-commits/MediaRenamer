package com.mediarenamer.app.storage

/** Why a directory listing could not be trusted. Every kind fails closed. */
enum class ListFailure { PERMISSION_REVOKED, PROVIDER_ERROR, INCOMPLETE }

/**
 * One child of the granted directory. [canRename] is null when the provider did not say
 * (unknown capability is treated as "cannot rename").
 */
data class StorageEntry(
    val documentId: String,
    val name: String,
    val uri: String,
    val isDirectory: Boolean,
    val canRename: Boolean?,
)

sealed class ListResult {
    data class Ok(val children: List<StorageEntry>) : ListResult()
    data class Failed(val kind: ListFailure, val message: String) : ListResult()
}

sealed class RenameOutcome {
    /** Provider claims success. Never trusted on its own: it is verified with a fresh listing. */
    data class Success(val documentId: String, val uri: String, val observedName: String?) : RenameOutcome()

    /** Provider refused, threw, or returned nothing. The real effect is unknown until re-listed. */
    data class Unknown(val message: String) : RenameOutcome()
}

/**
 * Storage adapter for exactly ONE explicitly granted directory (a SAF tree). Implementations must
 * not infer parents from arbitrary document URIs, and must not overwrite or delete anything.
 * SAF gives no atomic no-overwrite rename across providers, so callers re-list right before and
 * right after every mutation.
 */
interface DirectoryStorage {
    /** Stable identity of the granted tree (e.g. the tree URI string). */
    val treeId: String

    /** True only while a persisted read+write grant for [treeId] is still held. */
    fun hasGrant(): Boolean

    /** Complete listing of the direct children, or a failure. Partial listings must be failures. */
    fun listChildren(): ListResult

    /** Renames [documentId] (a child of the tree) to [newName]. Must never throw. */
    fun rename(documentId: String, newName: String): RenameOutcome
}
