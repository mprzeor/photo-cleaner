package pl.przeor.photocleaner.analysis

import pl.przeor.photocleaner.vision.VisualSignature
import java.io.File

/**
 * Everything the matcher needs to know about one photo. Produced once per scan (expensive:
 * decode + hash + EXIF). Matching only reads these values, so changing filters never
 * requires re-processing the image.
 */
class ImageFeatures(
    val file: File,
    val size: Long,
    val lastModified: Long,
    val width: Int,
    val height: Int,
    val aHash: Long,
    val dHash: Long,
    val pHash: Long,
    /** Normalised HSV histogram, [ImageHasher.HIST_BINS] entries summing to 1. */
    val histogram: FloatArray,
    val look: VisualSignature,
    val latitude: Double?,
    val longitude: Double?,
    /** EXIF DateTimeOriginal in millis, if present. */
    val takenAt: Long?,
) {
    val key: String get() = file.path
    val name: String get() = file.name
    /** Such a photo is not deleted, see [EditedPhoto]. */
    val isEdited: Boolean get() = EditedPhoto.isEdited(name)
    val effectiveTime: Long get() = takenAt ?: lastModified
    val hasLocation: Boolean get() = latitude != null && longitude != null
    val pixels: Long get() = width.toLong() * height
}

/** Photos the matcher considers to be the same shot as the best of them. [items] is sorted best-first. */
class DuplicateGroup(val items: List<ImageFeatures>) {
    val id: String = items.first().key
    val totalBytes: Long = items.sumOf { it.size }
    /** Space freed if everything except the best photo and the edited ones is deleted. */
    val reclaimableBytes: Long = items.drop(1).filterNot { it.isEdited }.sumOf { it.size }

    /** The group without the [trashed] photos, or null when fewer than two are left. */
    fun without(trashed: Set<String>): DuplicateGroup? =
        items.filterNot { it.key in trashed }.takeIf { it.size > 1 }?.let(::DuplicateGroup)
}
