package pl.przeor.photocleaner.geo.model

import android.net.Uri
import pl.przeor.photocleaner.geo.vision.VisualSignature
import java.io.File

/** Where the "taken at" timestamp came from. */
enum class DateSource { METADATA, FILE_NAME, NONE }

/** A photo or video found in the selected folder or one of its subfolders, together with the metadata we care about. */
data class MediaFile(
    val file: File,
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
) : MatchableFile {
    override val name: String get() = file.name

    /** For the code that writes, which goes by addresses. */
    val uri: Uri get() = Uri.fromFile(file)

    override val hasGps: Boolean get() = gps != null

    override val positionKnown: Boolean get() = metadataRead

    /** True when the capture date is stored in the metadata, not only in the file name. Shown to the user, never changed. */
    val hasDate: Boolean get() = takenAtSource == DateSource.METADATA

    /** Metadata date or the timestamp from a camera-style file name; never the modification date. */
    override val captureTime: Long? get() = takenAt
}
