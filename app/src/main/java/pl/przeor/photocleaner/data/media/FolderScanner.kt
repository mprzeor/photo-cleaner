package pl.przeor.photocleaner.data.media

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import pl.przeor.photocleaner.di.FolderListing

/** One image file found inside the selected folder. */
class ImageEntry(
    /** `<authority>|<documentId>` – independent of which parent folder was picked. */
    val key: String,
    val uri: Uri,
    val name: String,
    val size: Long,
    val lastModified: Long,
    val mimeType: String,
)

/**
 * Walks a folder chosen with ACTION_OPEN_DOCUMENT_TREE using DocumentsContract directly
 * (one query per directory) – far faster than DocumentFile.listFiles() on large trees.
 * A directory is taken whole or left out: one that a provider is still loading is waited for
 * (see [FolderListing]), and one that cannot be listed is skipped.
 */
class FolderScanner(private val resolver: ContentResolver) {

    private class Child(val documentId: String, val name: String, val mime: String, val size: Long, val lastModified: Long)

    fun listImages(treeUri: Uri, recursive: Boolean): List<ImageEntry> {
        val authority = treeUri.authority ?: "unknown"
        val rootId = DocumentsContract.getTreeDocumentId(treeUri)
        val result = ArrayList<ImageEntry>()
        val pending = ArrayDeque<String>()
        pending.add(rootId)

        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )

        while (pending.isNotEmpty()) {
            val dirId = pending.removeLast()
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, dirId)
            val children = try {
                FolderListing.whole({
                    FolderListing.ask(resolver, childrenUri, projection) { c ->
                        val docId = c.getString(0)
                        val name = c.getString(1)
                        if (docId == null || name == null) {
                            null
                        } else {
                            Child(docId, name, c.getString(2) ?: "", if (c.isNull(3)) 0L else c.getLong(3), if (c.isNull(4)) 0L else c.getLong(4))
                        }
                    }
                })
            } catch (e: Exception) {
                continue
            }

            for (child in children) {
                if (child.mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    // Skip hidden folders such as .thumbnails / .trashed
                    if (recursive && !child.name.startsWith(".")) pending.add(child.documentId)
                    continue
                }
                if (!child.mime.startsWith("image/")) continue
                // Skip hidden files: the system Trash keeps photos in place,
                // renamed to ".trashed-<id>-<name>", so they must not be re-listed.
                if (child.name.startsWith(".")) continue
                result.add(
                    ImageEntry(
                        key = "$authority|${child.documentId}",
                        uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, child.documentId),
                        name = child.name,
                        size = child.size,
                        lastModified = child.lastModified,
                        mimeType = child.mime,
                    )
                )
            }
        }
        return result
    }
}
