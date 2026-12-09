package com.mediarenamer.app.storage

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract

/**
 * SAF-backed [DirectoryStorage] for a tree granted via ACTION_OPEN_DOCUMENT_TREE. Only children of
 * the granted tree root are listed; parents are never inferred from single-document URIs.
 * Not wired to any UI yet. Device behaviour is unverified (see README).
 */
class SafDirectoryStorage(
    private val resolver: ContentResolver,
    private val treeUri: Uri,
) : DirectoryStorage {
    override val treeId: String = treeUri.toString()

    override fun hasGrant(): Boolean = DocumentsContract.isTreeUri(treeUri) &&
        resolver.persistedUriPermissions.any { it.uri == treeUri && it.isReadPermission && it.isWritePermission }

    override fun listChildren(): ListResult {
        if (!hasGrant()) return ListResult.Failed(ListFailure.PERMISSION_REVOKED, "No persisted grant")
        return try {
            val rootId = DocumentsContract.getTreeDocumentId(treeUri)
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, rootId)
            val cols = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_FLAGS,
            )
            val cursor = resolver.query(children, cols, null, null, null)
                ?: return ListResult.Failed(ListFailure.PROVIDER_ERROR, "Provider returned no cursor")
            cursor.use { c ->
                val extras = c.extras
                if (extras?.getBoolean(DocumentsContract.EXTRA_LOADING, false) == true) {
                    return ListResult.Failed(ListFailure.INCOMPLETE, "Provider is still loading")
                }
                if (extras?.getString(DocumentsContract.EXTRA_ERROR) != null) {
                    return ListResult.Failed(ListFailure.PROVIDER_ERROR, "Provider reported an error")
                }
                val out = ArrayList<StorageEntry>()
                while (c.moveToNext()) {
                    if (c.isNull(0) || c.isNull(1)) {
                        return ListResult.Failed(ListFailure.INCOMPLETE, "Entry without id or name")
                    }
                    val id = c.getString(0)
                    out += StorageEntry(
                        id, c.getString(1),
                        DocumentsContract.buildDocumentUriUsingTree(treeUri, id).toString(),
                        c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR,
                        if (c.isNull(3)) null else (c.getInt(3) and DocumentsContract.Document.FLAG_SUPPORTS_RENAME) != 0,
                    )
                }
                ListResult.Ok(out)
            }
        } catch (e: SecurityException) {
            ListResult.Failed(ListFailure.PERMISSION_REVOKED, "Permission denied")
        } catch (e: Exception) {
            ListResult.Failed(ListFailure.PROVIDER_ERROR, e.javaClass.simpleName)
        }
    }

    override fun rename(documentId: String, newName: String): RenameOutcome = try {
        val doc = DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId)
        val result = DocumentsContract.renameDocument(resolver, doc, newName)
        if (result == null) RenameOutcome.Unknown("Provider returned no URI")
        else RenameOutcome.Success(DocumentsContract.getDocumentId(result), result.toString(), null)
    } catch (e: Exception) {
        RenameOutcome.Unknown(e.javaClass.simpleName)
    }

    companion object {
        /** Persists read+write for a tree URI returned by ACTION_OPEN_DOCUMENT_TREE; only tree URIs are accepted. */
        fun persistGrant(resolver: ContentResolver, uri: Uri): Boolean {
            if (!DocumentsContract.isTreeUri(uri)) return false
            return try {
                resolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
                true
            } catch (e: SecurityException) { false }
        }
    }
}
