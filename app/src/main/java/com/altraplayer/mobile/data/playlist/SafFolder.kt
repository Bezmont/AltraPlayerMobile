package com.altraplayer.mobile.data.playlist

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.io.IOException

/** One document (file or folder) inside the chosen SAF tree. */
data class SafDoc(
    val documentId: String,
    val name: String,
    val isDirectory: Boolean,
    val lastModified: Long,
)

/**
 * Thin file operations over a Storage Access Framework tree (the chosen music folder), using
 * [DocumentsContract] directly. Blocking — call off the main thread.
 */
class SafFolder(private val resolver: ContentResolver, private val treeUri: Uri) {

    val rootDocumentId: String = DocumentsContract.getTreeDocumentId(treeUri)

    fun uriOf(documentId: String): Uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId)

    /** Whether the app holds a persisted *write* grant on the tree (a read-only grant can't edit). */
    fun canWrite(): Boolean =
        resolver.persistedUriPermissions.any { it.uri == treeUri && it.isWritePermission }

    fun children(parentId: String): List<SafDoc> {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentId)
        val out = ArrayList<SafDoc>()
        resolver.query(uri, PROJECTION, null, null, null)?.use { c ->
            while (c.moveToNext()) out += c.toDoc()
        }
        return out
    }

    fun stat(documentId: String): SafDoc? =
        runCatching {
            resolver.query(uriOf(documentId), PROJECTION, null, null, null)?.use { c ->
                if (c.moveToFirst()) c.toDoc() else null
            }
        }.getOrNull()

    fun read(documentId: String): ByteArray =
        resolver.openInputStream(uriOf(documentId))?.use { it.readBytes() }
            ?: throw IOException("Can't open $documentId")

    fun createDirectory(parentId: String, name: String): SafDoc {
        val uri = DocumentsContract.createDocument(resolver, uriOf(parentId), Document.MIME_TYPE_DIR, name)
            ?: throw IOException("Can't create folder $name")
        return stat(DocumentsContract.getDocumentId(uri)) ?: throw IOException("Created folder $name vanished")
    }

    /**
     * Writes [bytes] as `[fileName]` in [parentId] without ever exposing a half-written file
     * (§5, §9.6). SAF has no atomic replace, so: write `<fileName>.tmp`, delete [existing], then
     * rename the temp file into place. The real file is never opened for writing.
     */
    fun writeAtomically(parentId: String, fileName: String, bytes: ByteArray, existing: SafDoc?): SafDoc {
        val tmpName = fileName + PlaylistM3u.TEMP_SUFFIX
        children(parentId).filter { it.name == tmpName }.forEach { delete(it.documentId) }

        // octet-stream so the provider doesn't append an extension to the name we give it.
        val tmpUri = DocumentsContract.createDocument(resolver, uriOf(parentId), OCTET_STREAM, tmpName)
            ?: throw IOException("Can't create $tmpName")
        try {
            resolver.openOutputStream(tmpUri, "w")?.use { it.write(bytes) }
                ?: throw IOException("Can't open $tmpName for writing")
            if (existing != null && !DocumentsContract.deleteDocument(resolver, uriOf(existing.documentId))) {
                throw IOException("Can't replace ${existing.name}")
            }
            val finalUri = DocumentsContract.renameDocument(resolver, tmpUri, fileName) ?: tmpUri
            return stat(DocumentsContract.getDocumentId(finalUri))
                ?: throw IOException("Wrote $fileName but can't find it")
        } catch (e: Exception) {
            runCatching { DocumentsContract.deleteDocument(resolver, tmpUri) }
            throw e
        }
    }

    fun rename(documentId: String, newName: String): SafDoc {
        val uri = DocumentsContract.renameDocument(resolver, uriOf(documentId), newName)
            ?: uriOf(documentId)
        return stat(DocumentsContract.getDocumentId(uri)) ?: throw IOException("Renamed file vanished")
    }

    fun delete(documentId: String): Boolean =
        runCatching { DocumentsContract.deleteDocument(resolver, uriOf(documentId)) }.getOrDefault(false)

    private fun android.database.Cursor.toDoc() = SafDoc(
        documentId = getString(0),
        name = getString(1) ?: "",
        isDirectory = getString(2) == Document.MIME_TYPE_DIR,
        lastModified = if (isNull(3)) 0L else getLong(3),
    )

    private companion object {
        const val OCTET_STREAM = "application/octet-stream"
        val PROJECTION = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_LAST_MODIFIED,
        )
    }
}
