package pl.przeor.photocleaner.geo.meta

import android.media.MediaMetadataRetriever
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import pl.przeor.photocleaner.geo.model.DateSource
import pl.przeor.photocleaner.geo.model.GpsData
import java.io.File

/** Reads GPS position and capture time from photos (EXIF) and videos (MP4 metadata). */
object MetadataReader {
    private const val TAG = "MetadataReader"

    data class Meta(
        /** Usable position; null when absent or `0, 0`. */
        val gps: GpsData?,
        /** True when the file carried a `0, 0` position. */
        val gpsZero: Boolean,
        val takenAt: Long?,
        val source: DateSource,
        /**
         * False when the metadata could not be read: the file did not open, or the storage failed.
         * Whether the file has a position is then not known – which is not the same as having none.
         */
        val read: Boolean = true,
    )

    private class Found(val gps: GpsData?, val date: Long?)

    fun read(file: File, isVideo: Boolean): Meta {
        val found = try {
            if (isVideo) readVideo(file) else readImage(file)
        } catch (e: Exception) {
            Log.w(TAG, "Metadata read failed for $file", e)
            null
        }
        val rawGps = found?.gps
        val metadataDate = found?.date
        val read = found != null
        val gpsZero = rawGps?.isZero == true
        val gps = rawGps?.takeUnless { it.isZero }
        if (metadataDate != null) return Meta(gps, gpsZero, metadataDate, DateSource.METADATA, read)
        Parsers.dateFromFileName(file.name)?.let { return Meta(gps, gpsZero, it, DateSource.FILE_NAME, read) }
        return Meta(gps, gpsZero, null, DateSource.NONE, read)
    }

    private fun readImage(file: File): Found {
        val exif = ExifInterface(file)
        return Found(readGps(exif), readDate(exif))
    }

    /** Raw position from EXIF, including a `0, 0` one (callers decide what to do with it). */
    fun readGps(exif: ExifInterface): GpsData? {
        val latLong = exif.latLong ?: return null
        val altitude = if (exif.hasAttribute(ExifInterface.TAG_GPS_ALTITUDE)) exif.getAltitude(0.0) else null
        return GpsData(latLong[0], latLong[1], altitude)
    }

    fun readDate(exif: ExifInterface): Long? =
        Parsers.parseExifDate(
            exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL),
            exif.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL),
        ) ?: Parsers.parseExifDate(
            exif.getAttribute(ExifInterface.TAG_DATETIME_DIGITIZED),
            exif.getAttribute(ExifInterface.TAG_OFFSET_TIME_DIGITIZED),
        ) ?: Parsers.parseExifDate(
            exif.getAttribute(ExifInterface.TAG_DATETIME),
            exif.getAttribute(ExifInterface.TAG_OFFSET_TIME),
        )

    private fun readVideo(file: File): Found {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.path)
            return Found(
                gps = Parsers.parseIso6709(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION)),
                date = Parsers.parseVideoDate(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE)),
            )
        } finally {
            retriever.releaseQuietly()
        }
    }
}

/** Releases the retriever; a failure here leaves nothing to clean up and must not hide the result. */
internal fun MediaMetadataRetriever.releaseQuietly() {
    try {
        release()
    } catch (_: Exception) {
    }
}
