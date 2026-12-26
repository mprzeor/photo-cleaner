package pl.przeor.photocleaner.timeline.scan

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import pl.przeor.photocleaner.di.MediaWrites
import pl.przeor.photocleaner.files.MediaTypes
import pl.przeor.photocleaner.files.PhoneFolder
import pl.przeor.photocleaner.geo.scan.inParallel
import pl.przeor.photocleaner.timeline.meta.MetadataReader
import pl.przeor.photocleaner.timeline.meta.Parsers
import pl.przeor.photocleaner.timeline.model.MediaItem
import java.io.File
import java.io.IOException

/** Collects every photo and video of the picked folder and its subfolders and reads the capture date of each one. */
class FolderScanner {

    enum class Phase { LISTING, METADATA }

    /**
     * What a scan found. [unreadableFolders] is the number of subfolders that could not be listed:
     * their files are not among [items], and whoever shows the list has to say so.
     */
    class Result(val items: List<MediaItem>, val unreadableFolders: Int)

    suspend fun scan(folder: File, onProgress: (phase: Phase, done: Int, total: Int) -> Unit): Result =
        withContext(Dispatchers.IO) {
            onProgress(Phase.LISTING, 0, 0)
            val listing = PhoneFolder.list(folder) { ensureActive() }
            val files = listing.files.filter { MediaTypes.isMedia(it.file.name) }
            onProgress(Phase.METADATA, 0, files.size)
            // After a cancellation the files being read still finish, but report nothing (see [inParallel]).
            val items = inParallel(files, PARALLELISM, { done -> onProgress(Phase.METADATA, done, files.size) }) { toItem(it.file, it.folder) }
            Result(items, listing.unreadable)
        }

    /**
     * Re-reads one file after it has been modified. Throws when the file cannot be opened just
     * now: an item without a date would say the opposite of what was just written into the file,
     * and the caller knows better.
     */
    fun reload(item: MediaItem): MediaItem {
        val reloaded = toItem(item.file, item.folder)
        if (!reloaded.metadataRead) throw IOException("The file cannot be read right now")
        return reloaded
    }

    /** Builds the item for a listed file, with the metadata read from it. */
    private fun toItem(file: File, folder: String): MediaItem {
        val isVideo = MediaTypes.isVideo(file.name)
        val mime = MediaTypes.mimeOf(file.name)
        val meta = MediaWrites.reading { MetadataReader.readMetadata(file, mime, isVideo) }
        return MediaItem(
            file = file,
            folder = folder,
            mime = mime,
            size = file.length(),
            lastModified = file.lastModified(),
            isVideo = isVideo,
            takenAt = meta.captureDate?.epochMillis,
            nameDate = Parsers.dateFromFileName(file.name),
            zoneOffset = meta.captureDate?.offset,
            camera = meta.camera,
            metadataRead = meta.wasRead,
        )
    }

    private companion object {
        const val PARALLELISM = 4
    }
}
