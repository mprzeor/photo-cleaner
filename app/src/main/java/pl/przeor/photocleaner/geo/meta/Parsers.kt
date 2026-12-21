package pl.przeor.photocleaner.geo.meta

import pl.przeor.photocleaner.geo.model.GpsData
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Pure parsing/formatting helpers (no Android dependencies) for GPS strings and timestamps. */
object Parsers {
    private val ISO6709 = Regex("""^([+-]\d+(?:\.\d+)?)([+-]\d+(?:\.\d+)?)([+-]\d+(?:\.\d+)?)?""")
    private val LAT_LON = Regex("""^\s*([+-]?\d+(?:\.\d+)?)(?:\s*[,;]\s*|\s+)([+-]?\d+(?:\.\d+)?)\s*$""")
    private val EXIF_DATE = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss")
    private val FILE_NAME_DATE = Regex("""(\d{4})(\d{2})(\d{2})[_-]?(\d{2})(\d{2})(\d{2})""")
    private val VIDEO_UTC_FORMATS = listOf(
        DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss.SSS'Z'"),
        DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'"),
        DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'"),
        DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'"),
    )
    private val VIDEO_LOCAL_FORMATS = listOf(
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"),
        DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss"),
    )
    private const val MIN_PLAUSIBLE_YEAR = 1980

    /** Parses the Android/Apple location string, e.g. `+52.2297+021.0122/` or `+52.2297+021.0122+120.000/`. */
    fun parseIso6709(raw: String?): GpsData? {
        if (raw.isNullOrBlank()) return null
        val match = ISO6709.find(raw.trim()) ?: return null
        val lat = match.groupValues[1].toDoubleOrNull() ?: return null
        val lon = match.groupValues[2].toDoubleOrNull() ?: return null
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
        val alt = match.groupValues[3].takeIf { it.isNotEmpty() }?.toDoubleOrNull()
        return GpsData(lat, lon, alt)
    }

    /**
     * Decimal coordinates typed or pasted by hand, latitude first: `52.2297, 21.0122`,
     * `52.2297 21.0122` or `-33.8688;151.2093`. Null when the text is not two numbers in range.
     */
    fun parseLatLon(text: String?): GpsData? {
        if (text.isNullOrBlank()) return null
        val match = LAT_LON.find(text) ?: return null
        val lat = match.groupValues[1].toDoubleOrNull() ?: return null
        val lon = match.groupValues[2].toDoubleOrNull() ?: return null
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
        return GpsData(lat, lon)
    }

    /** Coordinates as text that [parseLatLon] reads back, precise to about 0.1 m. */
    fun formatLatLon(latitude: Double, longitude: Double): String =
        String.format(Locale.US, "%.6f, %.6f", latitude, longitude)

    /** EXIF `DateTimeOriginal` (`yyyy:MM:dd HH:mm:ss`) with an optional `OffsetTimeOriginal` such as `+02:00`. */
    fun parseExifDate(value: String?, offset: String?, zone: ZoneId = ZoneId.systemDefault()): Long? {
        if (value.isNullOrBlank()) return null
        return try {
            val local = LocalDateTime.parse(value.trim(), EXIF_DATE)
            if (local.year < MIN_PLAUSIBLE_YEAR) return null
            val zoneOffset = offset?.trim()?.takeIf { it.isNotEmpty() }?.let { runCatching { ZoneOffset.of(it) }.getOrNull() }
            if (zoneOffset != null) OffsetDateTime.of(local, zoneOffset).toInstant().toEpochMilli()
            else local.atZone(zone).toInstant().toEpochMilli()
        } catch (e: Exception) {
            null
        }
    }

    /** MP4 creation date as reported by MediaMetadataRetriever, e.g. `20240501T100000.000Z`. */
    fun parseVideoDate(value: String?, zone: ZoneId = ZoneId.systemDefault()): Long? {
        if (value.isNullOrBlank()) return null
        val text = value.trim()
        for (format in VIDEO_UTC_FORMATS) {
            runCatching { LocalDateTime.parse(text, format) }.getOrNull()?.let { local ->
                if (local.year < MIN_PLAUSIBLE_YEAR) return null
                return local.toInstant(ZoneOffset.UTC).toEpochMilli()
            }
        }
        runCatching { OffsetDateTime.parse(text, DateTimeFormatter.ISO_OFFSET_DATE_TIME) }.getOrNull()?.let {
            return if (it.year < MIN_PLAUSIBLE_YEAR) null else it.toInstant().toEpochMilli()
        }
        for (format in VIDEO_LOCAL_FORMATS) {
            runCatching { LocalDateTime.parse(text, format) }.getOrNull()?.let { local ->
                if (local.year < MIN_PLAUSIBLE_YEAR) return null
                return local.atZone(zone).toInstant().toEpochMilli()
            }
        }
        return null
    }

    /** Timestamp embedded in a camera-style file name (`20240501_120000.jpg`), interpreted as local time. */
    fun dateFromFileName(name: String, zone: ZoneId = ZoneId.systemDefault()): Long? {
        val match = FILE_NAME_DATE.find(name) ?: return null
        val (y, mo, d, h, mi, s) = match.destructured
        return try {
            val local = LocalDateTime.of(y.toInt(), mo.toInt(), d.toInt(), h.toInt(), mi.toInt(), s.toInt())
            if (local.year < MIN_PLAUSIBLE_YEAR) null else local.atZone(zone).toInstant().toEpochMilli()
        } catch (e: Exception) {
            null
        }
    }
}
