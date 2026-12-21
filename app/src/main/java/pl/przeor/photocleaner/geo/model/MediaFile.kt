package pl.przeor.photocleaner.geo.model

import android.net.Uri
import pl.przeor.photocleaner.geo.vision.VisualSignature

/** Where the "taken at" timestamp came from. */
enum class DateSource { METADATA, FILE_NAME, NONE }

/** A photo or video found in the selected folder or one of its subfolders, together with the metadata we care about. */
data class MediaFile(
    val uri: Uri,
    override val name: String,
    /** Folder of the file relative to the picked one: `""` for the picked folder itself, otherwise e.g. `Trip/Day 1`. */
    val folder: String,
    val mime: String,
    val size: Long,
    val lastModified: Long,
    override val isVideo: Boolean,
    /** Null when the file has no position or the position is `0, 0`. */
    val gps: GpsData?,
    /** True when the metadata contained a `0, 0` position (shown to the user, treated as missing). */
    val gpsZero: Boolean,
    val takenAt: Long?,
    val takenAtSource: DateSource,
    /** Visual signature from the thumbnail; filled in the second scan phase, null when unavailable. */
    override val visual: VisualSignature? = null,
    /** False when the metadata could not be read during the scan; see [positionKnown]. */
    val metadataRead: Boolean = true,
    /**
     * True when the scan found no position, but could only read the file in a way that may hide
     * it (read-only, on the phone's own storage); see [positionKnown].
     */
    val positionHidden: Boolean = false,
) : MatchableFile {
    override val hasGps: Boolean get() = gps != null

    override val positionKnown: Boolean get() = metadataRead && !positionHidden

    /** True when the capture date is stored in the metadata, not only in the file name. Shown to the user, never changed. */
    val hasDate: Boolean get() = takenAtSource == DateSource.METADATA

    /** Metadata date or the timestamp from a camera-style file name; never the modification date. */
    override val captureTime: Long? get() = takenAt
}
