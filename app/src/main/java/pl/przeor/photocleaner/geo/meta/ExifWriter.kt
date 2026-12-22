package pl.przeor.photocleaner.geo.meta

import android.content.Context
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import pl.przeor.photocleaner.geo.io.MediaAccess
import pl.przeor.photocleaner.geo.model.GpsData
import java.io.File
import java.io.IOException
import kotlin.math.abs

/** Writes the GPS position into a photo's EXIF. ExifInterface can only save JPEG, PNG and WebP. */
object ExifWriter {
    val WRITABLE_MIME_TYPES = setOf("image/jpeg", "image/png", "image/webp")

    /**
     * The tags copied verbatim from a photo source: where it was shot, and nothing else. What the
     * rest of a source's GPS block says is about that one shot, not about the place – which way
     * the camera pointed, how fast it moved, how exact the fix was and how it was found – so the
     * target keeps its own. `GPSDateStamp` and `GPSTimeStamp` are left out for the same reason:
     * they say when the source was shot, and no date or time of the target is ever changed.
     */
    val GPS_TAGS = listOf(
        ExifInterface.TAG_GPS_LATITUDE_REF,
        ExifInterface.TAG_GPS_LATITUDE,
        ExifInterface.TAG_GPS_LONGITUDE_REF,
        ExifInterface.TAG_GPS_LONGITUDE,
        ExifInterface.TAG_GPS_ALTITUDE_REF,
        ExifInterface.TAG_GPS_ALTITUDE,
    )

    /** Raw tag values of a source photo, so they can be copied verbatim (keeps the full precision). */
    fun readTags(context: Context, uri: Uri, tags: List<String>): Map<String, String> {
        val exif = MediaAccess.openForRead(context, uri).use { ExifInterface(it.pfd.fileDescriptor) }
        return tags.mapNotNull { tag -> exif.getAttribute(tag)?.let { tag to it } }.toMap()
    }

    /**
     * Copies [original] to [work] and writes [gps] into the EXIF of the copy; [original] itself is
     * not changed. [sourceTags] are the position tags of a photo source, whose position [gps] is:
     * those among [GPS_TAGS] are copied word for word, and no other tag of the source is taken.
     * Without them (the source is a video, the position was set by hand) [gps] is written as it
     * is. Either way the copy holds [gps] afterwards – that place, and that altitude or none – or
     * this throws.
     * The caller puts [work] in place of the photo (see [pl.przeor.photocleaner.geo.safety.SafeWriter]).
     */
    fun prepare(original: File, work: File, gps: GpsData, sourceTags: Map<String, String> = emptyMap()) {
        if (gps.isZero) throw IOException("0, 0 stands for no position, so it cannot be written as one")
        original.copyTo(work, overwrite = true)
        val exif = ExifInterface(work.absolutePath)
        applyGps(exif, gps, sourceTags)
        try {
            exif.saveAttributes()
        } catch (e: IOException) {
            throw IOException("Writing EXIF failed: ${e.message}", e)
        }
        if (!holds(ExifInterface(work.absolutePath), gps)) throw IOException("The GPS position does not read back from the photo")
    }

    private fun applyGps(exif: ExifInterface, gps: GpsData, sourceTags: Map<String, String>) {
        for ((tag, value) in sourceTags) {
            if (tag !in GPS_TAGS) continue
            try {
                exif.setAttribute(tag, value)
            } catch (_: RuntimeException) {
                // A donor value this library cannot store; the position is checked right below.
            }
        }
        // The donor's tags stay as they are when they give the requested position. Whatever else
        // the photo holds by now gives way to it: nothing, 0,0, a donor value the library could not
        // store – or a position that was not there (or could not be read) when the folder was
        // scanned. The user confirmed this position for this file, and that is what is reported.
        if (!holdsPlace(exif, gps)) exif.setLatLong(gps.latitude, gps.longitude)
        val altitude = gps.altitude
        if (altitude == null) {
            // An altitude left in the photo was never measured at the new place. Kept, it would be
            // read as part of this position, and handed on to every file this photo is a source for.
            exif.setAttribute(ExifInterface.TAG_GPS_ALTITUDE, null)
            exif.setAttribute(ExifInterface.TAG_GPS_ALTITUDE_REF, null)
        } else if (!holdsAltitude(exif, altitude)) {
            exif.setAltitude(altitude)
        }
    }

    /**
     * True when [exif] gives the position [gps] and nothing else: the place, allowing for how EXIF
     * stores it (degrees, minutes and fractions of a second), and the altitude – the same one, or
     * none when [gps] has none.
     */
    internal fun holds(exif: ExifInterface, gps: GpsData): Boolean = holdsPlace(exif, gps) && holdsAltitude(exif, gps.altitude)

    private fun holdsPlace(exif: ExifInterface, gps: GpsData): Boolean {
        val latLong = exif.latLong ?: return false
        // 0,0 is read as "no position" everywhere, so it never passes for a place that was asked
        // for, however near to it that place is.
        if (GpsData(latLong[0], latLong[1]).isZero) return false
        return abs(latLong[0] - gps.latitude) <= POSITION_TOLERANCE && abs(latLong[1] - gps.longitude) <= POSITION_TOLERANCE
    }

    private fun holdsAltitude(exif: ExifInterface, altitude: Double?): Boolean {
        val stored = if (exif.hasAttribute(ExifInterface.TAG_GPS_ALTITUDE)) exif.getAltitude(Double.NaN) else null
        return if (altitude == null) stored == null else stored != null && abs(stored - altitude) <= ALTITUDE_TOLERANCE
    }

    /** About 10 cm on the ground; the rounding of the stored fractions is far below that. */
    private const val POSITION_TOLERANCE = 1e-6

    /** Metres. */
    private const val ALTITUDE_TOLERANCE = 0.01
}
