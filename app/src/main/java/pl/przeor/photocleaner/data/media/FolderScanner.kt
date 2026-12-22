package pl.przeor.photocleaner.data.media

import android.content.ContentResolver
import android.database.Cursor
import android.net.Uri
import android.provider.DocumentsContract
import pl.przeor.photocleaner.di.DocumentKey
import pl.przeor.photocleaner.di.FolderListing
import java.util.concurrent.CancellationException

/** One image file found inside the selected folder. */
class ImageEntry(
    /** `<authority>|<documentId>` – independent of which parent folder was picked, and the same for the two ids a file of Documents has ([DocumentKey.oneId]). */
    val key: String,
    val uri: Uri,
    val name: String,
    val size: Long,
    val lastModified: Long,
    val mimeType: String,
) {
    companion object {
        /** The [key] of the document with the id [documentId] at the provider [authority]. */
        fun keyOf(authority: String, documentId: String): String = "$authority|${DocumentKey.oneId(authority, documentId)}"
    }
}

/**
 * Walks a folder chosen with ACTION_OPEN_DOCUMENT_TREE using DocumentsContract directly
 * (one query per directory) – far faster than DocumentFile.listFiles() on large trees.
 * A directory is taken whole or not at all: one that a provider is still loading is waited for
 * (see [FolderListing]). The picked folder has to be listed, or there is nothing to scan; a
 * subfolder that cannot be listed is left out and counted, so that the result can say what it
 * does not cover.
 */
class FolderScanner(private val resolver: ContentResolver) {

    /** The images found, and the number of subfolders that could not be listed and were left out. */
    class Listing(val images: List<ImageEntry>, val unreadableFolders: Int)

    /** One row of a directory listing. */
    internal class Child(val documentId: String, val name: String, val mime: String, val size: Long = 0L, val lastModified: Long = 0L)

    /** What [walk] found: the rows of the images, and the number of subfolders it had to leave out. */
    internal class Walked(val images: List<Child>, val unreadableFolders: Int)

    /**
     * [checkActive] runs before each directory is listed, and before each question and each wait
     * while one is still loading; it stops the scan by throwing (cancellation). Throws when the
     * picked folder itself cannot be listed.
     */
    fun listImages(treeUri: Uri, recursive: Boolean, checkActive: () -> Unit = {}): Listing {
        val authority = treeUri.authority ?: "unknown"
        val walked = walk(DocumentsContract.getTreeDocumentId(treeUri), recursive, checkActive) { directoryId ->
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, directoryId)
            FolderListing.whole({ FolderListing.ask(resolver, childrenUri, PROJECTION, ::readRow) }, checkActive)
        }
        val images = walked.images.map { child ->
            ImageEntry(
                key = ImageEntry.keyOf(authority, child.documentId),
                uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, child.documentId),
                name = child.name,
                size = child.size,
                lastModified = child.lastModified,
                mimeType = child.mime,
            )
        }
        return Listing(images, walked.unreadableFolders)
    }

    private fun readRow(c: Cursor): Child? {
        val documentId = c.getString(0)
        val name = c.getString(1)
        if (documentId == null || name == null) return null
        return Child(documentId, name, c.getString(2) ?: "", if (c.isNull(3)) 0L else c.getLong(3), if (c.isNull(4)) 0L else c.getLong(4))
    }

    internal companion object {
        private val PROJECTION = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )

        /**
         * The traversal itself, free of Android calls so that its rules can be unit-tested.
         * [children] lists one directory, given its document id.
         *
         * A failure on [rootId] propagates: an empty result would read as a folder without
         * photos. A failure on a subfolder leaves that subfolder out and is counted. A
         * cancellation is neither – it ends the walk, and is never a folder that could not be read.
         */
        fun walk(rootId: String, recursive: Boolean, checkActive: () -> Unit, children: (String) -> List<Child>): Walked {
            val images = ArrayList<Child>()
            val pending = ArrayDeque<String>()
            var unreadable = 0

            fun collect(entries: List<Child>) {
                for (child in entries) {
                    if (child.mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        // Skip hidden folders such as .thumbnails / .trashed
                        if (recursive && !child.name.startsWith(".")) pending.add(child.documentId)
                        continue
                    }
                    if (!child.mime.startsWith("image/")) continue
                    // Skip hidden files: the system Trash keeps photos in place,
                    // renamed to ".trashed-<id>-<name>", so they must not be re-listed.
                    if (child.name.startsWith(".")) continue
                    images.add(child)
                }
            }

            checkActive()
            collect(children(rootId))
            while (pending.isNotEmpty()) {
                val directoryId = pending.removeLast()
                checkActive()
                val entries = try {
                    children(directoryId)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    unreadable++
                    continue
                }
                collect(entries)
            }
            return Walked(images, unreadable)
        }
    }
}
