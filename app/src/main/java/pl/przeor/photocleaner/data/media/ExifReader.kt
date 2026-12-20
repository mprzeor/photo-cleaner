package pl.przeor.photocleaner.data.media

import android.content.ContentResolver
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

object ExifReader {
    class Meta(val latitude: Double?, val longitude: Double?, val takenAt: Long?)

    private val EMPTY = Meta(null, null, null)

    fun read(resolver: ContentResolver, uri: Uri): Meta = try {
        resolver.openInputStream(uri)?.use { stream ->
            val exif = ExifInterface(stream)
            val latLong = exif.latLong
            Meta(latLong?.getOrNull(0), latLong?.getOrNull(1), takenAt(exif::getAttribute))
        } ?: EMPTY
    } catch (e: Exception) {
        EMPTY
    }

    /**
     * When the picture was taken, in milliseconds since the epoch: the EXIF "original" time, else
     * the "digitized" one, else the plain date. [attribute] returns the text of an EXIF tag, or
     * null when the file does not have it.
     */
    internal fun takenAt(attribute: (String) -> String?): Long? =
        DATE_TAGS.firstNotNullOfOrNull { (date, subSeconds, offset) ->
            parseDateTime(attribute(date), attribute(subSeconds), attribute(offset))
        }

    /**
     * An EXIF date ("2024:05:17 14:03:21", or the same with dashes) as milliseconds since the
     * epoch, or null when there is none, it is all zeros (cameras write that for "unknown") or it
     * cannot be read.
     *
     * EXIF dates carry no time zone. With a usable [offset] ("+02:00") the result is the exact
     * moment; without one the text is read as if it were UTC. This is what ExifInterface's own
     * date getters do – they are not public API, so the same rules live here, and the fingerprint
     * cache keeps holding the values it was filled with.
     */
    internal fun parseDateTime(dateTime: String?, subSeconds: String?, offset: String?): Long? {
        if (dateTime == null || !NON_ZERO.matches(dateTime)) return null
        var millis = (parse(PRIMARY_FORMAT, dateTime) ?: parse(SECONDARY_FORMAT, dateTime))?.time ?: return null

        if (offset != null) {
            if (offset.length < 6) return null
            val hours = offset.substring(1, 3).toIntOrNull() ?: return null
            val minutes = offset.substring(4, 6).toIntOrNull() ?: return null
            val sign = offset[0]
            if ((sign == '+' || sign == '-') && offset[3] == ':' && hours <= 14) {
                // Local time is ahead of UTC for "+", so the offset is taken away to get UTC.
                val shift = (hours * 60 + minutes) * 60_000L
                millis += if (sign == '-') shift else -shift
            }
        }
        if (subSeconds != null) millis += subSecondMillis(subSeconds)
        return millis
    }

    /** "5" is half a second, "123456" is 123 ms; anything that is not a number counts as none. */
    private fun subSecondMillis(text: String): Long {
        val digits = text.take(3)
        var millis = digits.toLongOrNull() ?: return 0
        repeat(3 - digits.length) { millis *= 10 }
        return millis
    }

    // SimpleDateFormat is not thread-safe and files are read in parallel, hence one per call.
    private fun parse(pattern: String, text: String) =
        SimpleDateFormat(pattern, Locale.US).apply { timeZone = UTC }.parse(text, ParsePosition(0))

    private const val PRIMARY_FORMAT = "yyyy:MM:dd HH:mm:ss"
    private const val SECONDARY_FORMAT = "yyyy-MM-dd HH:mm:ss"
    private val UTC: TimeZone = TimeZone.getTimeZone("UTC")
    private val NON_ZERO = Regex(".*[1-9].*")

    /** Date tag, its sub-second tag and its UTC offset tag, most trustworthy first. */
    private val DATE_TAGS = listOf(
        Triple(
            ExifInterface.TAG_DATETIME_ORIGINAL,
            ExifInterface.TAG_SUBSEC_TIME_ORIGINAL,
            ExifInterface.TAG_OFFSET_TIME_ORIGINAL,
        ),
        Triple(
            ExifInterface.TAG_DATETIME_DIGITIZED,
            ExifInterface.TAG_SUBSEC_TIME_DIGITIZED,
            ExifInterface.TAG_OFFSET_TIME_DIGITIZED,
        ),
        Triple(ExifInterface.TAG_DATETIME, ExifInterface.TAG_SUBSEC_TIME, ExifInterface.TAG_OFFSET_TIME),
    )
}
