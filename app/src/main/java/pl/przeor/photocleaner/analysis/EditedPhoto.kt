package pl.przeor.photocleaner.analysis

import pl.przeor.photocleaner.files.MediaTypes
import java.io.File

/**
 * The user adds `_lr` to the name of a photo edited in Lightroom, `a_lr.jpg`, and keeps its
 * original, `a.dng` or `a.jpg`, in the folder `_raw` next to it. Duplicates does not delete an
 * edited photo.
 */
object EditedPhoto {
    private const val EDITED = "_lr"
    private const val ORIGINALS = "_raw"

    fun isEdited(name: String): Boolean = name.contains(EDITED, ignoreCase = true)

    /** Those of [photos] that are edited and have no original. */
    fun withoutOriginal(photos: List<File>): Set<File> =
        photos.filter { isEdited(it.name) }.groupBy { it.parentFile }.flatMapTo(HashSet()) { (folder, edited) ->
            val originals = File(folder, ORIGINALS).list().orEmpty()
                .filter { MediaTypes.isImage(it) }
                .mapTo(HashSet()) { it.lowercase().substringBeforeLast('.') }
            edited.filter { it.name.lowercase().substringBeforeLast(EDITED) !in originals }
        }
}
