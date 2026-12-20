package pl.przeor.photocleaner.geo.io

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import java.io.IOException

/** Thin wrappers over DocumentsContract for the folder picked with ACTION_OPEN_DOCUMENT_TREE. */
object SafOps {

    data class ChildDoc(
        val uri: Uri,
        val documentId: String,
        val name: String,
        val mime: String,
        val size: Long,
        val lastModified: Long,
    ) {
        val isDirectory: Boolean get() = mime == DocumentsContract.Document.MIME_TYPE_DIR
    }

    /** The folder the tree URI points at, as a listing entry. */
    fun treeRoot(treeUri: Uri): ChildDoc {
        val id = DocumentsContract.getTreeDocumentId(treeUri)
        return ChildDoc(
            uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id),
            documentId = id,
            name = "",
            mime = DocumentsContract.Document.MIME_TYPE_DIR,
            size = 0L,
            lastModified = 0L,
        )
    }

    /**
     * Every file under the picked folder, subfolders included, each with its folder relative to the
     * picked one (see [TreeWalker] for what is skipped). [onFolder] runs before each folder is listed.
     */
    fun listTree(resolver: ContentResolver, treeUri: Uri, onFolder: () -> Unit = {}): TreeWalker.Listing<ChildDoc> =
        TreeWalker.walk(
            root = treeRoot(treeUri),
            children = { listChildren(resolver, treeUri, it.uri) },
            isFolder = { it.isDirectory },
            name = { it.name },
            key = { it.documentId },
            onFolder = onFolder,
        )

    /** Human-readable folder name, e.g. `Internal storage/DCIM/Camera`. */
    fun displayName(treeUri: Uri): String {
        val id = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull() ?: return treeUri.toString()
        val volume = id.substringBefore(':')
        val path = id.substringAfter(':', "")
        val volumeName = if (volume == "primary") "Internal storage" else volume
        return if (path.isEmpty()) volumeName else "$volumeName/$path"
    }

    fun listChildren(resolver: ContentResolver, treeUri: Uri, parentDocumentUri: Uri): List<ChildDoc> {
        val parentId = DocumentsContract.getDocumentId(parentDocumentUri)
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
        val result = ArrayList<ChildDoc>()
        resolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                val documentId = cursor.getString(0) ?: continue
                val name = cursor.getString(1) ?: continue
                result += ChildDoc(
                    uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId),
                    documentId = documentId,
                    name = name,
                    mime = cursor.getString(2) ?: "",
                    size = if (cursor.isNull(3)) 0L else cursor.getLong(3),
                    lastModified = if (cursor.isNull(4)) 0L else cursor.getLong(4),
                )
            }
        } ?: throw IOException("Cannot read the folder contents")
        return result
    }
}
