package pl.przeor.photocleaner.timeline.ui

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

/** Date formatting for the UI (English names, 24-hour clock). */
object Formats {
    private val locale: Locale = Locale.ENGLISH
    private val DATE_TIME = DateTimeFormatter.ofPattern("d MMMM yyyy, HH:mm:ss", locale)
    private val DAY = DateTimeFormatter.ofPattern("EEEE, d MMMM", locale)
    private val SHORT_DAY = DateTimeFormatter.ofPattern("d MMM yyyy", locale)
    private val MONTH = DateTimeFormatter.ofPattern("LLLL yyyy", locale)
    private val TIME = DateTimeFormatter.ofPattern("HH:mm", locale)

    fun dateTime(millis: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        DATE_TIME.format(Instant.ofEpochMilli(millis).atZone(zone))

    fun dayTitle(date: LocalDate): String = DAY.format(date).capitalized()

    /** Compact day label for the fast-scroll bubble, e.g. `4 lis 2026`. */
    fun shortDay(date: LocalDate): String = SHORT_DAY.format(date)

    fun monthTitle(month: YearMonth): String = MONTH.format(month).capitalized()

    fun time(local: LocalDateTime): String = TIME.format(local)

    /** The UTC offset of [zone] at [millis], e.g. `UTC+02:00` (`UTC` for zero). */
    fun zoneLabel(zone: ZoneId, millis: Long): String {
        val offset = zone.rules.getOffset(Instant.ofEpochMilli(millis))
        return if (offset.totalSeconds == 0) "UTC" else "UTC${offset.id}"
    }

    fun fileSize(bytes: Long): String = when {
        bytes >= 1L shl 30 -> String.format(Locale.US, "%.2f GB", bytes / (1L shl 30).toDouble())
        bytes >= 1L shl 20 -> String.format(Locale.US, "%.1f MB", bytes / (1L shl 20).toDouble())
        bytes >= 1L shl 10 -> String.format(Locale.US, "%.0f kB", bytes / 1024.0)
        else -> "$bytes B"
    }

    /** Difference between the new and the current date as text, e.g. `3 d 2 h later than the current date`. */
    fun timeDelta(deltaMs: Long): String {
        if (deltaMs == 0L) return "same as the current date"
        val seconds = abs(deltaMs) / 1000
        val magnitude = when {
            seconds < 60 -> "$seconds s"
            seconds < 3600 -> "${seconds / 60} min ${seconds % 60} s"
            seconds < 86_400 -> "${seconds / 3600} h ${(seconds % 3600) / 60} min"
            else -> "${seconds / 86_400} d ${(seconds % 86_400) / 3600} h"
        }
        return if (deltaMs > 0) "$magnitude later than the current date" else "$magnitude earlier than the current date"
    }

    private fun String.capitalized(): String = replaceFirstChar { if (it.isLowerCase()) it.titlecase(locale) else it.toString() }
}
