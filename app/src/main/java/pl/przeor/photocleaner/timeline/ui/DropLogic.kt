package pl.przeor.photocleaner.timeline.ui

import pl.przeor.photocleaner.timeline.model.ZoneInfo
import pl.przeor.photocleaner.timeline.model.ZoneResolver
import pl.przeor.photocleaner.timeline.model.ZoneSource
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import kotlin.math.min

/** Where a dragged thumbnail would land. */
sealed interface DropTarget {
    /** Right before (`after = false`) or right after (`after = true`) another file, in list order. */
    data class BesideItem(val key: String, val after: Boolean) : DropTarget

    /** On a day or month header: same time of day, that day / month. */
    data class OnHeader(val key: String) : DropTarget
}

enum class CellKind { MEDIA, HEADER }

/** Screen rectangle of one visible grid cell, in grid coordinates (pixels). */
data class CellBox(val key: String, val left: Int, val top: Int, val right: Int, val bottom: Int) {
    fun contains(x: Int, y: Int): Boolean = x >= left && x < right && y >= top && y < bottom
}

/**
 * Resolves the drop target under the pointer. A pointer in the empty space at the end of a row
 * counts as "after the last file of that row".
 */
fun findDropTarget(
    cells: List<CellBox>,
    x: Int,
    y: Int,
    draggedKey: String,
    kindOf: (String) -> CellKind?,
): DropTarget? {
    val hit = cells.firstOrNull { it.contains(x, y) }
    if (hit != null) {
        return when (kindOf(hit.key)) {
            CellKind.HEADER -> DropTarget.OnHeader(hit.key)
            CellKind.MEDIA -> if (hit.key == draggedKey) null else DropTarget.BesideItem(hit.key, after = x >= (hit.left + hit.right) / 2)
            null -> null
        }
    }
    val row = cells.filter { it.key != draggedKey && y >= it.top && y < it.bottom && kindOf(it.key) == CellKind.MEDIA }
    row.filter { it.right <= x }.maxByOrNull { it.right }?.let { return DropTarget.BesideItem(it.key, after = true) }
    row.filter { it.left > x }.minByOrNull { it.left }?.let { return DropTarget.BesideItem(it.key, after = false) }
    return null
}

/**
 * Zone a date copied from a neighbour is written in: the neighbour's display zone. A zone the
 * neighbour carries itself is reported as copied; a borrowed or device zone keeps its own label.
 */
fun zoneForNeighbour(neighbour: ZoneInfo): ZoneInfo =
    if (neighbour.source == ZoneSource.FILE) neighbour.copy(source = ZoneSource.NEIGHBOUR) else neighbour

/**
 * Zone the date in a file's name is read in, for a file placed at [timelineTime]: that of the
 * nearest file in time which has one – a file that carries its zone, or a dated photo, whose local
 * time the device zone shows as it is. Files without a date of their own are passed over: in a run
 * of pictures saved from a chat, the one in the middle takes the zone of the camera photo next to
 * the run, not the device zone its undated neighbours are shown in. The same rule, and the same
 * limit in time, as for a video without a zone ([ZoneResolver.inferAt]); a zone copied from a
 * file that carries it is reported as copied.
 */
fun zoneForNameDate(zones: ZoneResolver, timelineTime: Long): ZoneInfo {
    val nearest = zones.inferAt(timelineTime)
    return if (nearest.source == ZoneSource.INFERRED) nearest.copy(source = ZoneSource.NEIGHBOUR) else nearest
}

/**
 * True when writing [newTime] in [newZone] would leave a file as it is shown now, at
 * [currentTime] in [currentZone]: the same second, at the same offset from UTC. The same second
 * at another offset is a change. The timeline is ordered by local time, so the file moves – and
 * that is what dropping it beside a file from another zone asks for, when the two happen to be
 * a second apart. A file without a date ([currentTime] is null) has nothing to stay as it is.
 */
fun leavesDateAsItIs(currentTime: Long?, currentZone: ZoneId, newTime: Long, newZone: ZoneId): Boolean {
    if (currentTime == null) return false
    val second = Math.floorDiv(newTime, 1000L)
    if (Math.floorDiv(currentTime, 1000L) != second) return false
    val instant = Instant.ofEpochSecond(second)
    return currentZone.rules.getOffset(instant) == newZone.rules.getOffset(instant)
}

/** One second before/after [otherTime], depending on the list direction. */
fun timeBeside(otherTime: Long, after: Boolean, newestFirst: Boolean): Long {
    val laterInTime = after != newestFirst
    return otherTime + if (laterInTime) 1000L else -1000L
}

/**
 * [date] at the time of day the dragged file is currently shown with (read in [fromZone]), expressed
 * in [toZone] – the zone the file will be shown in after the move.
 */
fun timeOnDay(draggedTime: Long, date: LocalDate, fromZone: ZoneId, toZone: ZoneId = fromZone): Long {
    val time = Instant.ofEpochMilli(draggedTime).atZone(fromZone).toLocalTime()
    return date.atTime(time).atZone(toZone).toInstant().toEpochMilli()
}

/** Same day of month (clamped) and time of day as the dragged file (read in [fromZone]), in [month], expressed in [toZone]. */
fun timeInMonth(draggedTime: Long, month: YearMonth, fromZone: ZoneId, toZone: ZoneId = fromZone): Long {
    val local = Instant.ofEpochMilli(draggedTime).atZone(fromZone)
    val day = min(local.dayOfMonth, month.lengthOfMonth())
    return month.atDay(day).atTime(local.toLocalTime()).atZone(toZone).toInstant().toEpochMilli()
}

/**
 * The instant to write, and the zone it will then be shown in, for a file that is shown in a
 * zone borrowed from the files around it (a video without a zone of its own) and is to show a
 * given local time. [timeIn] gives that local time as an instant in a zone; [start] is the zone
 * to try first.
 *
 * The zone is borrowed at the instant that is written, and that instant depends on the zone: one
 * picked at a first guess may no longer be the nearest at the instant it leads to, and the file
 * would then show another hour, or land on another day, than the preview said. So the pair is
 * looked for that agrees with itself. Where there is none – the local time falls between what
 * two neighbours with different offsets lay claim to – the last instant tried stands, together
 * with the zone it will really be shown in: the preview then shows what the timeline will, which
 * is not the local time that was asked for.
 */
fun settleBorrowedZone(zones: ZoneResolver, start: ZoneId, timeIn: (ZoneId) -> Long): Pair<Long, ZoneInfo> {
    var time = timeIn(start)
    repeat(BORROW_ROUNDS) {
        val shown = zones.inferAt(time)
        val again = timeIn(shown.zone)
        if (again == time) return time to shown
        time = again
    }
    return time to zones.inferAt(time)
}

/** Two zones that keep handing a file to each other never agree, however often they are asked. */
private const val BORROW_ROUNDS = 4

/**
 * What the confirmation dialog proposes once the time of day was set to [hour]:[minute]: the
 * instant, and the zone it is shown in. [newTime] and [zone] are what was proposed to begin with.
 * A file that keeps its zone has the time of day set in that zone. One that borrows its zone
 * ([borrowFrom] is given) may come to borrow another one at the new instant, so the two are
 * settled again ([settleBorrowedZone]).
 */
fun proposalAt(newTime: Long, zone: ZoneInfo, hour: Int, minute: Int, borrowFrom: ZoneResolver?): Pair<Long, ZoneInfo> {
    if (borrowFrom == null) return withTimeOfDay(newTime, hour, minute, zone.zone) to zone
    val local = Instant.ofEpochMilli(newTime).atZone(zone.zone).toLocalDateTime()
        .withHour(hour.coerceIn(0, 23))
        .withMinute(minute.coerceIn(0, 59))
    return settleBorrowedZone(borrowFrom, zone.zone) { local.atZone(it).toInstant().toEpochMilli() }
}

/** [epochMillis] with its hour and minute (in [zone]) replaced by [hour] and [minute]; seconds are kept. */
fun withTimeOfDay(epochMillis: Long, hour: Int, minute: Int, zone: ZoneId): Long =
    Instant.ofEpochMilli(epochMillis).atZone(zone)
        .withHour(hour.coerceIn(0, 23))
        .withMinute(minute.coerceIn(0, 59))
        .toInstant().toEpochMilli()
