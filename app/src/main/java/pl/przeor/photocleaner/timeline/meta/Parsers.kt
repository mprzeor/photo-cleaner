package pl.przeor.photocleaner.timeline.meta

import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.temporal.ChronoField

/** Pure parsing/formatting helpers (no Android dependencies) for timestamps. */
object Parsers {
    private val EXIF_DATE = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss")
    private val APPLE_DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssxx")
    private val FILE_NAME_DATE = Regex("""(?<!\d)(\d{4})(\d{2})(\d{2})[_-]?(\d{2})(\d{2})(\d{2})(?!\d)""")
    private val VIDEO_UTC_FORMATS = listOf(
        DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss.SSS'Z'"),
        DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'"),
        DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'"),
        DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'"),
    )
    private val OFFSET_FORMATS = listOf(
        // `+02:00` or `Z`, with any fraction of a second.
        DateTimeFormatter.ISO_OFFSET_DATE_TIME,
        // `+0200`, with any fraction of a second as well: every form the date writer keeps when it
        // rewrites a textual date (see `Mp4DateWriter.inFormOf`) has to read back here.
        DateTimeFormatterBuilder()
            .appendPattern("yyyy-MM-dd'T'HH:mm:ss")
            .optionalStart().appendFraction(ChronoField.NANO_OF_SECOND, 1, 9, true).optionalEnd()
            .appendPattern("xx")
            .toFormatter(),
    )
    private val VIDEO_LOCAL_FORMATS = listOf(
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"),
        DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss"),
    )
    const val MIN_PLAUSIBLE_YEAR = 1980

    /**
     * True when a date written as [epochMillis], with its local time in [zone], is one this app
     * reads back. A year before [MIN_PLAUSIBLE_YEAR] is taken for a field that was never set – in
     * EXIF by the local time, in a video header by the time in UTC – so such a date would be
     * written, verified, and then shown as no date at all.
     */
    fun isReadableDate(epochMillis: Long, zone: ZoneId): Boolean {
        val instant = Instant.ofEpochMilli(epochMillis)
        return instant.atZone(zone).year >= MIN_PLAUSIBLE_YEAR && instant.atZone(ZoneOffset.UTC).year >= MIN_PLAUSIBLE_YEAR
    }

    /** EXIF `OffsetTime*` value such as `+02:00` as a ZoneOffset, or null when absent or malformed. */
    fun parseExifOffset(value: String?): ZoneOffset? =
        value?.trim()?.takeIf { it.isNotEmpty() }?.let { runCatching { ZoneOffset.of(it) }.getOrNull() }

    /** EXIF `DateTimeOriginal` (`yyyy:MM:dd HH:mm:ss`) with an optional `OffsetTimeOriginal` such as `+02:00`. */
    fun parseExifDate(value: String?, offset: String?, zone: ZoneId = ZoneId.systemDefault()): Long? {
        if (value.isNullOrBlank()) return null
        return try {
            val local = LocalDateTime.parse(value.trim(), EXIF_DATE)
            if (local.year < MIN_PLAUSIBLE_YEAR) return null
            val zoneOffset = parseExifOffset(offset)
            if (zoneOffset != null) OffsetDateTime.of(local, zoneOffset).toInstant().toEpochMilli()
            else local.atZone(zone).toInstant().toEpochMilli()
        } catch (e: Exception) {
            null
        }
    }

    /** Formats epoch millis as the EXIF `yyyy:MM:dd HH:mm:ss` local-time string in [zone]. */
    fun formatExifDate(epochMillis: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        EXIF_DATE.format(Instant.ofEpochMilli(epochMillis).atZone(zone))

    /** The EXIF `OffsetTime*` value (`+02:00`) for [epochMillis] in [zone]. */
    fun formatExifOffset(epochMillis: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        val offset = zone.rules.getOffset(Instant.ofEpochMilli(epochMillis))
        return if (offset.totalSeconds == 0) "+00:00" else offset.id
    }

    /** QuickTime `com.apple.quicktime.creationdate` value, e.g. `2024-05-01T12:34:56+0200` (always 24 characters). */
    fun formatAppleDate(epochMillis: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        APPLE_DATE.format(Instant.ofEpochMilli(epochMillis).atZone(zone))

    /** A date carrying its own offset, e.g. `2024-05-01T12:34:56+0200` or ISO `2024-05-01T12:34:56+02:00`. */
    fun parseOffsetDateTime(value: String?): OffsetDateTime? {
        if (value.isNullOrBlank()) return null
        val text = value.trim()
        for (format in OFFSET_FORMATS) {
            runCatching { OffsetDateTime.parse(text, format) }.getOrNull()?.let {
                return if (it.year < MIN_PLAUSIBLE_YEAR) null else it
            }
        }
        return null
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
        parseOffsetDateTime(text)?.let { return it.toInstant().toEpochMilli() }
        for (format in VIDEO_LOCAL_FORMATS) {
            runCatching { LocalDateTime.parse(text, format) }.getOrNull()?.let { local ->
                if (local.year < MIN_PLAUSIBLE_YEAR) return null
                return local.atZone(zone).toInstant().toEpochMilli()
            }
        }
        return null
    }

    /** The timestamp embedded in a camera-style file name (`IMG_20240501_120000.jpg`) as a zone-less local time. */
    fun localDateTimeFromFileName(name: String): LocalDateTime? {
        val match = FILE_NAME_DATE.find(name) ?: return null
        val (y, mo, d, h, mi, s) = match.destructured
        return try {
            val local = LocalDateTime.of(y.toInt(), mo.toInt(), d.toInt(), h.toInt(), mi.toInt(), s.toInt())
            if (local.year < MIN_PLAUSIBLE_YEAR) null else local
        } catch (e: Exception) {
            null
        }
    }

    /** [localDateTimeFromFileName] interpreted in [zone], as epoch millis. */
    fun dateFromFileName(name: String, zone: ZoneId = ZoneId.systemDefault()): Long? =
        localDateTimeFromFileName(name)?.atZone(zone)?.toInstant()?.toEpochMilli()

    /** A bare UTC offset such as Samsung's `samsung.android.utc_offset` (`+0100`, `+01:00`, `Z`), or null. */
    fun parseVideoOffset(value: String?): ZoneOffset? {
        val v = value?.trimEnd('\u0000')?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return runCatching { ZoneOffset.of(v) }.getOrNull()
    }

    /** Offset of [zone] at [epochMillis] in the compact `+0100` form Samsung uses. */
    fun formatCompactOffset(epochMillis: Long, zone: ZoneId): String =
        COMPACT_OFFSET.format(Instant.ofEpochMilli(epochMillis).atZone(zone))

    private val COMPACT_OFFSET = DateTimeFormatter.ofPattern("xx")
}
