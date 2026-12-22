package pl.przeor.photocleaner.geo.scan

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import pl.przeor.photocleaner.di.MediaWrites
import pl.przeor.photocleaner.geo.io.SafOps
import pl.przeor.photocleaner.geo.meta.MetadataReader
import pl.przeor.photocleaner.geo.model.MediaFile
import pl.przeor.photocleaner.geo.vision.SemanticEmbedder
import pl.przeor.photocleaner.geo.vision.SignatureLoader
import java.util.Locale

/**
 * Lists the picked folder with all its subfolders, reads GPS + date metadata of every photo and
 * video found and, when at least one file needs fixing, computes the visual signature of every file
 * (each may be a file to fix or the source for another one). The same list is both the set of
 * files to fix and the pool of possible sources, so a match can come from any folder of the tree.
 */
class FolderScanner(private val context: Context) {

    enum class Phase { METADATA, VISUAL }

    data class Result(
        /** Every media file of the tree, the picked folder first, then subfolder by subfolder. */
        val files: List<MediaFile>,
        /** Subfolders that were searched. */
        val subfolders: Int,
        /** Subfolders that could not be listed and were left out. */
        val unreadableFolders: Int,
        /** Whether the neural image embedder could be loaded for this scan. */
        val semanticModel: Boolean,
    )

    suspend fun scan(treeUri: Uri, onProgress: (phase: Phase, done: Int, total: Int) -> Unit): Result = withContext(Dispatchers.IO) {
        val listing = SafOps.listTree(context.contentResolver, treeUri) { ensureActive() }
        val media = listing.files.filter { MediaTypes.isMedia(it.item.name, it.item.mime) }

        onProgress(Phase.METADATA, 0, media.size)
        val files = inParallel(media, PARALLELISM, { done -> onProgress(Phase.METADATA, done, media.size) }) { found ->
            val child = found.item
            val isVideo = MediaTypes.isVideo(child.name, child.mime)
            val meta = MediaWrites.reading { MetadataReader.read(context, child.uri, child.name, isVideo) }
            MediaFile(
                uri = child.uri,
                name = child.name,
                folder = found.folder,
                mime = MediaTypes.effectiveMime(child.name, child.mime),
                size = child.size,
                lastModified = child.lastModified,
                isVideo = isVideo,
                gps = meta.gps,
                gpsZero = meta.gpsZero,
                takenAt = meta.takenAt,
                takenAtSource = meta.source,
                metadataRead = meta.read,
                positionHidden = meta.positionHidden,
            )
        }

        // Looks only matter when something is missing; then every file may be a target or a source.
        var semanticModel = false
        val analysed = if (files.none { it.needs.isNotEmpty() }) {
            files
        } else {
            onProgress(Phase.VISUAL, 0, files.size)
            val embedder = SemanticEmbedder.open(context)
            semanticModel = embedder != null
            try {
                val signatures = SignatureLoader(context, embedder)
                inParallel(files, PARALLELISM, { done -> onProgress(Phase.VISUAL, done, files.size) }) { file ->
                    file.copy(visual = MediaWrites.reading { signatures.load(file.uri, file.isVideo) })
                }
            } finally {
                embedder?.close()
            }
        }

        Result(
            files = analysed.sortedWith(compareBy({ it.folder.lowercase(Locale.ROOT) }, { it.name.lowercase(Locale.ROOT) })),
            subfolders = listing.subfolders,
            unreadableFolders = listing.unreadable,
            semanticModel = semanticModel,
        )
    }

    private companion object {
        const val PARALLELISM = 4
    }
}
