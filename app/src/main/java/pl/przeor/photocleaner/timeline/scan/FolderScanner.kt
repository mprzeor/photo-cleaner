package pl.przeor.photocleaner.timeline.scan

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import pl.przeor.photocleaner.di.MediaWrites
import pl.przeor.photocleaner.geo.io.TreeWalker
import pl.przeor.photocleaner.geo.scan.inParallel
import pl.przeor.photocleaner.timeline.io.SafOps
import pl.przeor.photocleaner.timeline.meta.MetadataReader
import pl.przeor.photocleaner.timeline.meta.Parsers
import pl.przeor.photocleaner.timeline.model.MediaItem
import java.io.IOException

/**
 * Walks the picked folder recursively, collects every photo and video and reads the capture
 * date of each one. Hidden entries (names starting with a dot, e.g. `.thumbnails`) are skipped,
 * and a folder or a file the provider shows in two places counts once (see [TreeWalker]): the
 * timeline identifies a file by its document.
 */
class FolderScanner(private val context: Context) {

    enum class Phase { LISTING, METADATA }

    /**
     * What a scan found. [unreadableFolders] is the number of subfolders that could not be listed:
     * their files are not among [items], and whoever shows the list has to say so.
     */
    class Result(val items: List<MediaItem>, val unreadableFolders: Int)

    suspend fun scan(treeUri: Uri, onProgress: (phase: Phase, done: Int, total: Int) -> Unit): Result =
        withContext(Dispatchers.IO) {
            val resolver = context.contentResolver
            val rootId = DocumentsContract.getTreeDocumentId(treeUri)
            val root = SafOps.ChildDoc(
                uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootId),
                documentId = rootId,
                name = "",
                mime = DocumentsContract.Document.MIME_TYPE_DIR,
                size = 0L,
                lastModified = 0L,
            )
            var listed = 0
            onProgress(Phase.LISTING, 0, 0)
            val listing = try {
                TreeWalker.walk(
                    root = root,
                    children = { folder ->
                        SafOps.listChildren(resolver, treeUri, folder.documentId) { ensureActive() }
                            .filter { it.isDirectory || (!TreeWalker.isHidden(it.name) && MediaTypes.isMedia(it.name, it.mime)) }
                            .also { kept ->
                                listed += kept.count { !it.isDirectory }
                                onProgress(Phase.LISTING, listed, 0)
                            }
                    },
                    isFolder = { it.isDirectory },
                    name = { it.name },
                    key = { it.documentId },
                    onFolder = { ensureActive() },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Only the picked folder itself fails the walk. Without it there is no result at all.
                throw IOException("Cannot read the folder (${e.message ?: e.javaClass.simpleName})", e)
            }
            if (listing.unreadable > 0) Log.w(TAG, "${listing.unreadable} subfolders could not be listed")
            val files = listing.files
            onProgress(Phase.METADATA, 0, files.size)
            // After a cancellation the files being read still finish, but report nothing (see [inParallel]).
            val items = inParallel(files, PARALLELISM, { done -> onProgress(Phase.METADATA, done, files.size) }) { toItem(it.item, it.folder) }
            Result(items, listing.unreadable)
        }

    /**
     * Re-reads one file after it has been modified. Throws when the file cannot be opened just
     * now: an item without a date would say the opposite of what was just written into the file,
     * and the caller knows better.
     */
    fun reload(treeUri: Uri, item: MediaItem): MediaItem {
        val fresh = SafOps.queryDocument(context.contentResolver, treeUri, item.uri)
        val child = fresh ?: SafOps.ChildDoc(item.uri, item.documentId, item.name, item.mime, item.size, item.lastModified)
        val reloaded = toItem(child, item.folder)
        if (!reloaded.metadataRead) throw IOException("The file cannot be read right now")
        return reloaded
    }

    /** Builds the item for a listed file, with the metadata read from it. */
    private fun toItem(child: SafOps.ChildDoc, folder: String): MediaItem {
        val isVideo = MediaTypes.isVideo(child.name, child.mime)
        val mime = MediaTypes.effectiveMime(child.name, child.mime)
        val meta = MediaWrites.reading { MetadataReader.readMetadata(context, child.uri, child.name, mime, isVideo) }
        return MediaItem(
            uri = child.uri,
            documentId = child.documentId,
            name = child.name,
            folder = folder,
            mime = mime,
            size = child.size,
            lastModified = child.lastModified,
            isVideo = isVideo,
            takenAt = meta.captureDate?.epochMillis,
            nameDate = Parsers.dateFromFileName(child.name),
            zoneOffset = meta.captureDate?.offset,
            camera = meta.camera,
            metadataRead = meta.wasRead,
        )
    }

    private companion object {
        const val TAG = "FolderScanner"
        const val PARALLELISM = 4
    }
}
