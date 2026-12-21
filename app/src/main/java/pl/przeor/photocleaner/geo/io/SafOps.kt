package pl.przeor.photocleaner.geo.io

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import pl.przeor.photocleaner.di.FolderListing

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
     * picked one (see [TreeWalker] for what is skipped). [onFolder] runs before each folder is
     * listed, and before each question and each wait while one is still loading; it stops the
     * listing by throwing, e.g. to honour cancellation.
     */
    fun listTree(resolver: ContentResolver, treeUri: Uri, onFolder: () -> Unit = {}): TreeWalker.Listing<ChildDoc> =
        TreeWalker.walk(
            root = treeRoot(treeUri),
            children = { listChildren(resolver, treeUri, it.uri, onFolder) },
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

    /**
     * Direct children of the folder [parentDocumentUri], all of them (see [FolderListing]).
     * [checkActive] runs before each question and each wait while the folder is still loading.
     */
    fun listChildren(resolver: ContentResolver, treeUri: Uri, parentDocumentUri: Uri, checkActive: () -> Unit = {}): List<ChildDoc> {
        val parentId = DocumentsContract.getDocumentId(parentDocumentUri)
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
        val ask = {
            FolderListing.ask(resolver, childrenUri, projection) { cursor ->
                val documentId = cursor.getString(0)
                val name = cursor.getString(1)
                if (documentId == null || name == null) {
                    null
                } else {
                    ChildDoc(
                        uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId),
                        documentId = documentId,
                        name = name,
                        mime = cursor.getString(2) ?: "",
                        size = if (cursor.isNull(3)) 0L else cursor.getLong(3),
                        lastModified = if (cursor.isNull(4)) 0L else cursor.getLong(4),
                    )
                }
            }
        }
        return FolderListing.whole(ask, checkActive)
    }
}
