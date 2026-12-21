package pl.przeor.photocleaner.timeline.ui

import pl.przeor.photocleaner.timeline.model.MediaItem
import pl.przeor.photocleaner.timeline.model.ZoneResolver
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth

/** One row/cell of the timeline grid. */
sealed interface TimelineEntry {
    val key: String

    data class Month(val month: YearMonth, val title: String, val count: Int) : TimelineEntry {
        override val key: String = "month:$month"
    }

    data class Day(val date: LocalDate, val title: String, val count: Int, val undated: Int) : TimelineEntry {
        override val key: String = "day:$date"
    }

    data class Media(val item: MediaItem, val local: LocalDateTime, val timeLabel: String) : TimelineEntry {
        override val key: String get() = item.key
    }
}

private class Placed(val item: MediaItem, val local: LocalDateTime)

/**
 * Sorts the files chronologically and interleaves month and day headers. Each file is placed by
 * its local time in the zone [zones] assigns to it (its own offset, a zone borrowed from nearby
 * photos, or the device zone), which is the time the camera showed when the picture was taken.
 */
fun buildEntries(items: List<MediaItem>, newestFirst: Boolean, zones: ZoneResolver): List<TimelineEntry> {
    val placed = items.map { item ->
        Placed(item, Instant.ofEpochMilli(item.timelineTime).atZone(zones.zoneOf(item.key).zone).toLocalDateTime())
    }
    val comparator = compareBy<Placed> { it.local }.thenBy { it.item.name.lowercase() }
    val sorted = placed.sortedWith(if (newestFirst) comparator.reversed() else comparator)

    val dayTotals = HashMap<LocalDate, IntArray>()
    val monthTotals = HashMap<YearMonth, Int>()
    for (entry in sorted) {
        val date = entry.local.toLocalDate()
        val counts = dayTotals.getOrPut(date) { IntArray(2) }
        counts[0]++
        if (!entry.item.hasMetadataDate) counts[1]++
        monthTotals.merge(YearMonth.from(date), 1, Int::plus)
    }

    val result = ArrayList<TimelineEntry>(sorted.size + dayTotals.size + monthTotals.size)
    var currentMonth: YearMonth? = null
    var currentDay: LocalDate? = null
    for (entry in sorted) {
        val date = entry.local.toLocalDate()
        val month = YearMonth.from(date)
        if (month != currentMonth) {
            result += TimelineEntry.Month(month, Formats.monthTitle(month), monthTotals.getValue(month))
            currentMonth = month
            currentDay = null
        }
        if (date != currentDay) {
            val counts = dayTotals.getValue(date)
            result += TimelineEntry.Day(date, Formats.dayTitle(date), counts[0], counts[1])
            currentDay = date
        }
        result += TimelineEntry.Media(entry.item, entry.local, Formats.time(entry.local))
    }
    return result
}
