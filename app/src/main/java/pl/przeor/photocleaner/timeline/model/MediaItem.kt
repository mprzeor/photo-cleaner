package pl.przeor.photocleaner.timeline.model

import pl.przeor.photocleaner.timeline.meta.Parsers
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.abs

/** Where the timestamp that places a file on the timeline came from. */
enum class DateSource { METADATA, FILE_NAME, FILE_MODIFIED }

/** A photo or video found in the selected folder, with the dates we care about. */
data class MediaItem(
    val file: File,
    /** Sub-folder relative to the picked folder, empty for files directly inside it. */
    val folder: String,
    val mime: String,
    val size: Long,
    val lastModified: Long,
    val isVideo: Boolean,
    /** Capture time from EXIF / MP4 metadata; null when the file carries none (shown with a red frame). */
    val takenAt: Long?,
    /** Timestamp parsed from a camera-style file name; places undated files on the timeline and decides the orange frame. */
    val nameDate: Long?,
    /**
     * Time zone the capture time was recorded in: EXIF `OffsetTimeOriginal` (`+02:00`) for photos,
     * the offset of the QuickTime creation-date string for videos. Null when the file has none.
     */
    val zoneOffset: ZoneOffset? = null,
    /** Maker, model and vendor evidence from the metadata; decides the blue frame. */
    val camera: CameraInfo = CameraInfo.EMPTY,
    /**
     * False when the file could not be opened while the folder was read. It is shown like a file
     * without a date, but nothing is known about it.
     */
    val metadataRead: Boolean = true,
) {
    val key: String get() = file.path

    val name: String get() = file.name

    val hasMetadataDate: Boolean get() = takenAt != null

    /**
     * True for a video without a zone of its own: its date is a bare instant, and it is shown in
     * a zone borrowed from the files nearest to it in time (see [ZoneResolver]). A new date moves
     * it among other files, so the zone it is shown in can change with the date.
     */
    val borrowsZone: Boolean get() = isVideo && zoneOffset == null

    /**
     * True when nothing is known about the date in this file: it could not be read, and the app
     * has not written one into it since. It is shown like a file without a date and may well
     * have one, so it is read again before anything is written to it.
     */
    val dateUnknown: Boolean get() = !metadataRead && takenAt == null

    /** False (blue frame) unless the metadata shows a Samsung Galaxy camera. */
    val fromSamsungGalaxy: Boolean get() = camera.isSamsungGalaxy

    /** False (green frame) when the file is not named the way the camera of a Samsung Galaxy names its files. */
    val hasCameraName: Boolean get() = CameraFileName.matches(name)

    /**
     * True (orange frame) for a photo whose capture date is a minute or more off the date in its
     * name, read in the zone of the photo. Videos are left out: their date is an instant without a
     * zone, and it may be the one at which the recording ended.
     */
    val dateDiffersFromName: Boolean
        get() {
            if (isVideo || takenAt == null) return false
            val named = (if (zoneOffset == null) nameDate else Parsers.dateFromFileName(name, zoneOffset)) ?: return false
            return abs(takenAt - named) >= 60_000
        }

    /** The name such a camera would have given this file; null when it has one that fits its date, or no capture date to make it of. */
    fun cameraName(zone: ZoneId): String? =
        takenAt?.takeIf { !hasCameraName || dateDiffersFromName }?.let { CameraFileName.of(it, zone, name) }

    /** The time this file is shown at on the timeline. */
    val timelineTime: Long get() = takenAt ?: nameDate ?: lastModified

    val timelineSource: DateSource
        get() = when {
            takenAt != null -> DateSource.METADATA
            nameDate != null -> DateSource.FILE_NAME
            else -> DateSource.FILE_MODIFIED
        }

    /** Zone to display this file's time in: its own offset when known, otherwise [device]. */
    fun displayZone(device: ZoneId): ZoneId = zoneOffset ?: device

    /**
     * This file with the date that was just written into it: [epochMillis], and the offset of
     * [zone] when the file now names that zone itself ([zoneInFile]). Otherwise the zone is left
     * as it was read: a photo without a field for it has none, and a video that names none goes
     * on borrowing one from the files around it ([borrowsZone]) instead of lending them a zone
     * that is in no file. It stands in when the file cannot be read again right after the write.
     * It is what the app wrote, not what it read, so it counts as not read ([metadataRead]).
     */
    fun withWrittenDate(epochMillis: Long, zone: ZoneId, zoneInFile: Boolean): MediaItem =
        copy(
            takenAt = epochMillis,
            zoneOffset = if (zoneInFile) zone.rules.getOffset(Instant.ofEpochMilli(epochMillis)) else zoneOffset,
            metadataRead = false,
        )
}
