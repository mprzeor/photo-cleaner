package pl.przeor.photocleaner.geo.meta

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import pl.przeor.photocleaner.geo.io.MediaAccess
import pl.przeor.photocleaner.geo.model.DateSource
import pl.przeor.photocleaner.geo.model.GpsData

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
        /**
         * True when the file was read and no position found in it, but through a view that may
         * have had the position taken out (see [MediaAccess.showsPosition]). Whether the file has
         * one is then not known either.
         */
        val positionHidden: Boolean = false,
    )

    /** What one read gave, and the way the file was opened for it. */
    private class Found(val gps: GpsData?, val date: Long?, val route: MediaAccess.Route)

    fun read(context: Context, uri: Uri, name: String, isVideo: Boolean): Meta {
        val found = try {
            if (isVideo) readVideo(context, uri) else readImage(context, uri)
        } catch (e: Exception) {
            Log.w(TAG, "Metadata read failed for $name", e)
            null
        }
        val rawGps = found?.gps
        val metadataDate = found?.date
        val read = found != null
        val gpsZero = rawGps?.isZero == true
        val gps = rawGps?.takeUnless { it.isZero }
        val hidden = found != null && positionHidden(rawGps, MediaAccess.showsPosition(found.route, uri.authority))
        if (metadataDate != null) return Meta(gps, gpsZero, metadataDate, DateSource.METADATA, read, hidden)
        Parsers.dateFromFileName(name)?.let { return Meta(gps, gpsZero, it, DateSource.FILE_NAME, read, hidden) }
        return Meta(gps, gpsZero, null, DateSource.NONE, read, hidden)
    }

    /**
     * True when a read that gave the position [found] says nothing about whether the file has
     * one: the view it was read through does not show positions ([shown] is false), and what a
     * position that was taken out leaves is none at all, or `0, 0`. A real position that came
     * through such a view is the file's own.
     */
    internal fun positionHidden(found: GpsData?, shown: Boolean): Boolean = !shown && (found == null || found.isZero)

    private fun readImage(context: Context, uri: Uri): Found =
        MediaAccess.openForRead(context, uri).use { opened ->
            val exif = ExifInterface(opened.pfd.fileDescriptor)
            Found(readGps(exif), readDate(exif), opened.route)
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

    private fun readVideo(context: Context, uri: Uri): Found {
        val retriever = MediaMetadataRetriever()
        try {
            MediaAccess.openForRead(context, uri).use { opened ->
                retriever.setDataSource(opened.pfd.fileDescriptor)
                val gps = Parsers.parseIso6709(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION))
                val date = Parsers.parseVideoDate(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE))
                return Found(gps, date, opened.route)
            }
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
