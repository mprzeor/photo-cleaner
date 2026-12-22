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
import java.time.ZoneOffset

/**
 * Walks the picked folder recursively, collects every photo and video and reads the capture
 * date of each one. Hidden entries (names starting with a dot, e.g. `.thumbnails`) are skipped,
 * and a folder or a file the provider shows in two places counts once (see [TreeWalker]): the
 * timeline identifies a file by its document.
 *
 * Listing a folder is cheap; opening and parsing every file is what takes the time. Files that
 * [CachedFile.stillDescribes] (same size and modification time as when they were last read) are
 * therefore taken from what is already known, and only new or changed files are opened.
 */
class FolderScanner(private val context: Context) {

    enum class Phase { LISTING, METADATA }

    /**
     * What a scan found. [unreadableFolders] is the number of subfolders that could not be listed:
     * their files are not among [items], and whoever shows the list has to say so.
     */
    class Result(val items: List<MediaItem>, val unreadableFolders: Int)

    /**
     * [known] is what earlier scans learned, by document id; pass an empty map to read every file.
     * In the [Phase.METADATA] progress, `total` counts only the files that have to be read.
     */
    suspend fun scan(
        treeUri: Uri,
        known: Map<String, CachedFile>,
        onProgress: (phase: Phase, done: Int, total: Int) -> Unit,
    ): Result =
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
                // Only the picked folder itself fails the walk. Without it there is no result at all;
                // reporting "no files" would also throw away everything remembered about it.
                throw IOException("Cannot read the folder (${e.message ?: e.javaClass.simpleName})", e)
            }
            if (listing.unreadable > 0) Log.w(TAG, "${listing.unreadable} subfolders could not be listed")
            val found = listing.files.map { it.item to it.folder }

            val items = arrayOfNulls<MediaItem>(found.size)
            val toRead = ArrayList<Int>()
            found.forEachIndexed { index, (child, path) ->
                val cached = known[child.documentId]
                    ?.takeIf { it.stillDescribes(child.size, child.lastModified, MediaTypes.isVideo(child.name, child.mime)) }
                if (cached != null) items[index] = toItem(child, path, cached.metadata()) else toRead += index
            }
            Log.d(TAG, "Scan: ${found.size} files, ${found.size - toRead.size} unchanged, ${toRead.size} to read")
            if (toRead.isNotEmpty()) {
                onProgress(Phase.METADATA, 0, toRead.size)
                // After a cancellation the files being read still finish, but report nothing (see [inParallel]).
                val read = inParallel(toRead, PARALLELISM, { done -> onProgress(Phase.METADATA, done, toRead.size) }) { index ->
                    found[index].let { (child, path) -> toItem(child, path) }
                }
                toRead.forEachIndexed { n, index -> items[index] = read[n] }
            }
            Result(items.map { it!! }, listing.unreadable)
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

    /** Builds the item for a listed file; its metadata is read from the file unless [remembered] is given. */
    private fun toItem(child: SafOps.ChildDoc, folder: String, remembered: MetadataReader.FileMetadata? = null): MediaItem {
        val isVideo = MediaTypes.isVideo(child.name, child.mime)
        val mime = MediaTypes.effectiveMime(child.name, child.mime)
        val meta = remembered ?: MediaWrites.reading { MetadataReader.readMetadata(context, child.uri, child.name, mime, isVideo) }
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

/** The part of a [MediaItem] worth keeping between runs. */
fun MediaItem.toCached(): CachedFile =
    CachedFile(documentId, name, folder, mime, size, lastModified, isVideo, takenAt, zoneOffset?.totalSeconds, camera)

/**
 * What is worth remembering of these files. One that could not be opened is left out: remembered
 * as "has no date" it would not be read again until the file changes.
 */
fun List<MediaItem>.toCache(): List<CachedFile> = filter { it.metadataRead }.map { it.toCached() }

/** A remembered file as a timeline item of the tree [treeUri], for showing the folder before it has been checked for changes. */
fun CachedFile.toItem(treeUri: Uri): MediaItem = MediaItem(
    uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId),
    documentId = documentId,
    name = name,
    folder = folder,
    mime = mime,
    size = size,
    lastModified = lastModified,
    isVideo = isVideo,
    takenAt = takenAt,
    nameDate = Parsers.dateFromFileName(name),
    zoneOffset = zoneOffsetSeconds?.let(ZoneOffset::ofTotalSeconds),
    camera = camera,
)

private fun CachedFile.metadata(): MetadataReader.FileMetadata = MetadataReader.FileMetadata(
    captureDate = takenAt?.let { MetadataReader.CaptureDate(it, zoneOffsetSeconds?.let(ZoneOffset::ofTotalSeconds)) },
    camera = camera,
)
