package pl.przeor.photocleaner.timeline.meta

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import pl.przeor.photocleaner.timeline.model.CameraInfo
import pl.przeor.photocleaner.timeline.scan.MediaTypes
import java.io.IOException
import java.time.ZoneOffset

/** Reads the capture time from photos (EXIF) and videos (MP4 `mvhd`, or whatever MediaMetadataRetriever knows). */
object MetadataReader {
    private const val TAG = "MetadataReader"

    /** Capture instant plus the time zone it was recorded in, when the file says so. */
    data class CaptureDate(val epochMillis: Long, val offset: ZoneOffset?)

    /** Everything the timeline needs from one file. */
    data class FileMetadata(
        val captureDate: CaptureDate?,
        /** Maker / model and vendor evidence (EXIF for photos, MP4 atoms for videos). */
        val camera: CameraInfo,
        /**
         * False when the file could not be opened, so nothing is known about it. That is not a file
         * without a date: it must not be remembered as one, nor shown as one right after a date
         * went into it.
         */
        val wasRead: Boolean = true,
    ) {
        companion object {
            val EMPTY = FileMetadata(null, CameraInfo.EMPTY)

            /** Stands in for a file that could not be opened. */
            val UNREAD = FileMetadata(null, CameraInfo.EMPTY, wasRead = false)
        }
    }

    /** EXIF date tags with their matching `OffsetTime*` tag (EXIF 2.31), most specific first. */
    private val EXIF_DATE_TAGS = listOf(
        ExifInterface.TAG_DATETIME_ORIGINAL to ExifInterface.TAG_OFFSET_TIME_ORIGINAL,
        ExifInterface.TAG_DATETIME_DIGITIZED to ExifInterface.TAG_OFFSET_TIME_DIGITIZED,
        ExifInterface.TAG_DATETIME to ExifInterface.TAG_OFFSET_TIME,
    )

    /**
     * Capture date and camera of the file. [FileMetadata.UNREAD] when the file could not be opened
     * (the storage is away, the provider is busy); a file that opens and says nothing gives an
     * empty result that counts as read.
     */
    fun readMetadata(context: Context, uri: Uri, name: String, mime: String, isVideo: Boolean): FileMetadata = try {
        if (isVideo) readVideo(context, uri, name, mime) else readImage(context, uri)
    } catch (e: Exception) {
        Log.w(TAG, "Metadata read failed for $name", e)
        FileMetadata.UNREAD
    }

    private fun open(context: Context, uri: Uri): ParcelFileDescriptor =
        context.contentResolver.openFileDescriptor(uri, "r") ?: throw IOException("Cannot open the file")

    private fun readImage(context: Context, uri: Uri): FileMetadata =
        open(context, uri).use { pfd ->
            val exif = ExifInterface(pfd.fileDescriptor)
            FileMetadata(
                captureDate = readDate(exif),
                camera = CameraInfo(
                    make = exif.getAttribute(ExifInterface.TAG_MAKE).clean(),
                    model = exif.getAttribute(ExifInterface.TAG_MODEL).clean(),
                    software = exif.getAttribute(ExifInterface.TAG_SOFTWARE).clean(),
                ),
            )
        }

    private fun String?.clean(): String? = this?.trim()?.trimEnd('\u0000')?.takeIf { it.isNotEmpty() }

    fun readDate(exif: ExifInterface): CaptureDate? {
        for ((dateTag, offsetTag) in EXIF_DATE_TAGS) {
            val offsetValue = exif.getAttribute(offsetTag)
            val millis = Parsers.parseExifDate(exif.getAttribute(dateTag), offsetValue) ?: continue
            return CaptureDate(millis, Parsers.parseExifOffset(offsetValue))
        }
        return null
    }

    private fun readVideo(context: Context, uri: Uri, name: String, mime: String): FileMetadata {
        var date: CaptureDate? = null
        var info: CameraInfo? = null
        var parsed = false
        if (MediaTypes.isIsoBmff(name, mime)) {
            // A file that does not open is a failed read, and the caller hears of it; so is one
            // that the storage stops handing over half-way. Headers this parser cannot make sense
            // of are not: the retriever below gets its turn.
            open(context, uri).asReadOnlyTarget().use { opened ->
                val target = ReadWatch(opened)
                try {
                    val loaded = Mp4Atoms.load(target)
                    if (loaded != null) {
                        parsed = true
                        val dates = Mp4DateWriter.datesFrom(loaded.moov)
                        // `mvhd` is UTC only; the QuickTime text date or Samsung's utc_offset key tells us the zone.
                        val millis = dates.creationMillis ?: Parsers.parseOffsetDateTime(dates.textDate)?.toInstant()?.toEpochMilli()
                        if (millis != null) date = CaptureDate(millis, dates.offset)
                        info = Mp4Metadata.from(loaded.moov, loaded.topLevelTypes, Mp4Metadata.readTrailer(target))
                    }
                } catch (e: Exception) {
                    Log.d(TAG, "moov read failed for $name: $e")
                }
                target.failure?.let { throw it }
            }
        }
        if (date == null) {
            val retrieved = readWithRetriever(context, uri)
            if (!wasRead(parsed, retrieved.opened)) throw IOException("Neither the header nor the system's reader could make anything of the video")
            date = retrieved.date?.let { CaptureDate(it, null) }
        }
        return FileMetadata(date, info ?: CameraInfo.EMPTY)
    }

    /**
     * Whether a video that gave no date was read at all: its header was understood ([parsed]), or
     * the system's reader could at least open it ([retrieverOpened]). When neither got anywhere –
     * a provider that hands out something that cannot be read, say – nothing is known about the
     * file, which is not the same as knowing that it has no date.
     */
    internal fun wasRead(parsed: Boolean, retrieverOpened: Boolean): Boolean = parsed || retrieverOpened

    /** What the system's reader made of a video: whether it could open it, and the date it then gave. */
    private class Retrieved(val opened: Boolean, val date: Long?)

    private fun readWithRetriever(context: Context, uri: Uri): Retrieved {
        val retriever = MediaMetadataRetriever()
        try {
            return open(context, uri).use { pfd ->
                try {
                    retriever.setDataSource(pfd.fileDescriptor)
                } catch (e: RuntimeException) {
                    Log.d(TAG, "The retriever cannot open $uri: $e")
                    return@use Retrieved(opened = false, date = null)
                }
                val date = try {
                    Parsers.parseVideoDate(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE))
                } catch (e: RuntimeException) {
                    // Opened, and then no date to be had from it: the file was read, it just gives none.
                    Log.d(TAG, "The retriever gives no date for $uri: $e")
                    null
                }
                Retrieved(opened = true, date = date)
            }
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
                // Nothing left to clean up, and it must not hide the result.
            }
        }
    }
}
