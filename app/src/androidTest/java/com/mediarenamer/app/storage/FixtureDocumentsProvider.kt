package com.mediarenamer.app.storage

import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import java.io.File
import java.io.FileNotFoundException

/**
 * Disposable, test-only provider over a flat directory in the TEST app's cache. It never touches
 * user storage. Document id = file name; the root id is [ROOT_ID].
 */
class FixtureDocumentsProvider : DocumentsProvider() {
    override fun onCreate(): Boolean = true

    private fun dir(): File = File(context!!.cacheDir, DIR_NAME).apply { mkdirs() }

    private fun file(id: String): File {
        if (id == ROOT_ID) return dir()
        if (id.contains('/') || id == ".." || id == ".") throw FileNotFoundException(id)
        return File(dir(), id)
    }

    private fun row(c: MatrixCursor, id: String) {
        val f = file(id)
        if (id != ROOT_ID && !f.exists()) throw FileNotFoundException(id)
        val isDir = f.isDirectory
        c.newRow().add(Document.COLUMN_DOCUMENT_ID, id)
            .add(Document.COLUMN_DISPLAY_NAME, if (id == ROOT_ID) "fixtures" else f.name)
            .add(Document.COLUMN_MIME_TYPE, if (isDir) Document.MIME_TYPE_DIR else "video/x-matroska")
            .add(Document.COLUMN_FLAGS, if (isDir) 0 else Document.FLAG_SUPPORTS_RENAME)
            .add(Document.COLUMN_SIZE, f.length())
            .add(Document.COLUMN_LAST_MODIFIED, f.lastModified())
    }

    override fun queryRoots(projection: Array<String>?): Cursor {
        val c = MatrixCursor(projection ?: arrayOf(Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_FLAGS, Root.COLUMN_TITLE, Root.COLUMN_ICON))
        c.newRow().add(Root.COLUMN_ROOT_ID, ROOT_ID).add(Root.COLUMN_DOCUMENT_ID, ROOT_ID)
            .add(Root.COLUMN_FLAGS, 0).add(Root.COLUMN_TITLE, "Fixtures").add(Root.COLUMN_ICON, android.R.drawable.ic_menu_gallery)
        return c
    }

    override fun queryDocument(documentId: String, projection: Array<String>?): Cursor =
        MatrixCursor(projection ?: DEFAULT_COLUMNS).also { row(it, documentId) }

    override fun queryChildDocuments(parentDocumentId: String, projection: Array<String>?, sortOrder: String?): Cursor {
        val c = MatrixCursor(projection ?: DEFAULT_COLUMNS)
        if (parentDocumentId == ROOT_ID) dir().listFiles()?.sortedBy { it.name }?.forEach { row(c, it.name) }
        return c
    }

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor =
        ParcelFileDescriptor.open(file(documentId), ParcelFileDescriptor.parseMode(mode))

    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean =
        parentDocumentId == ROOT_ID && documentId != ROOT_ID

    /** Plain rename that refuses to overwrite; the provider does NOT auto-suffix. */
    override fun renameDocument(documentId: String, displayName: String): String {
        val src = file(documentId)
        val dst = File(dir(), displayName)
        if (!src.exists() || displayName.contains('/') || dst.exists()) throw FileNotFoundException("rename refused")
        if (!src.renameTo(dst)) throw FileNotFoundException("rename failed")
        return displayName
    }

    companion object {
        const val AUTHORITY = "com.mediarenamer.app.test.fixtures"
        const val ROOT_ID = "root"
        const val DIR_NAME = "saf-fixtures"
        private val DEFAULT_COLUMNS = arrayOf(
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_FLAGS, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED,
        )
    }
}
