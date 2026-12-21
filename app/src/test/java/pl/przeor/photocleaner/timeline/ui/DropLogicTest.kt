package pl.przeor.photocleaner.timeline.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.przeor.photocleaner.timeline.model.ZoneCandidate
import pl.przeor.photocleaner.timeline.model.ZoneInfo
import pl.przeor.photocleaner.timeline.model.ZoneResolver
import pl.przeor.photocleaner.timeline.model.ZoneSource
import java.time.ZoneOffset
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId

class DropLogicTest {
    private val zone: ZoneId = ZoneId.of("Europe/Warsaw")

    // Row 0: day header spanning the width; row 1: three thumbnails of 100px, 4px gaps; row 2: one thumbnail.
    private val cells = listOf(
        CellBox("day:2024-05-01", 0, 0, 312, 40),
        CellBox("a", 0, 44, 100, 144),
        CellBox("b", 104, 44, 204, 144),
        CellBox("c", 208, 44, 308, 144),
        CellBox("d", 0, 148, 100, 248),
    )
    private val kinds = mapOf(
        "day:2024-05-01" to CellKind.HEADER,
        "a" to CellKind.MEDIA, "b" to CellKind.MEDIA, "c" to CellKind.MEDIA, "d" to CellKind.MEDIA,
    )
    private fun find(x: Int, y: Int, dragged: String = "d") = findDropTarget(cells, x, y, dragged) { kinds[it] }

    @Test
    fun headerUnderPointerIsTheTarget() {
        assertEquals(DropTarget.OnHeader("day:2024-05-01"), find(150, 20))
    }

    @Test
    fun leftHalfInsertsBeforeRightHalfAfter() {
        assertEquals(DropTarget.BesideItem("b", after = false), find(110, 100))
        assertEquals(DropTarget.BesideItem("b", after = true), find(190, 100))
    }

    @Test
    fun draggedCellItselfIsNotATarget() {
        assertNull(find(50, 200))
    }

    @Test
    fun emptySpaceAtRowEndAttachesAfterLastCell() {
        assertEquals(DropTarget.BesideItem("d", after = true), find(250, 200, dragged = "a"))
    }

    @Test
    fun gapBetweenCellsAttachesToPreviousCell() {
        assertEquals(DropTarget.BesideItem("a", after = true), find(102, 100))
    }

    @Test
    fun nothingBelowTheGrid() {
        assertNull(find(50, 400))
    }

    @Test
    fun besideTimesFollowListDirection() {
        assertEquals(1_001_000L, timeBeside(1_000_000L, after = true, newestFirst = false))
        assertEquals(999_000L, timeBeside(1_000_000L, after = false, newestFirst = false))
        assertEquals(999_000L, timeBeside(1_000_000L, after = true, newestFirst = true))
        assertEquals(1_001_000L, timeBeside(1_000_000L, after = false, newestFirst = true))
    }

    @Test
    fun dayDropKeepsTimeOfDay() {
        val dragged = LocalDateTime.of(2024, 5, 1, 14, 30, 15).atZone(zone).toInstant().toEpochMilli()
        val result = timeOnDay(dragged, LocalDate.of(2023, 12, 24), zone)
        assertEquals(LocalDateTime.of(2023, 12, 24, 14, 30, 15), LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(result), zone))
    }

    @Test
    fun monthDropClampsDayOfMonth() {
        val dragged = LocalDateTime.of(2024, 5, 31, 9, 0, 0).atZone(zone).toInstant().toEpochMilli()
        val result = timeInMonth(dragged, YearMonth.of(2024, 2), zone)
        assertEquals(LocalDateTime.of(2024, 2, 29, 9, 0, 0), LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(result), zone))
    }

    @Test
    fun timeOfDaySlidersKeepDateAndSeconds() {
        val base = LocalDateTime.of(2024, 5, 1, 14, 30, 15).atZone(zone).toInstant().toEpochMilli()
        val result = withTimeOfDay(base, 9, 7, zone)
        assertEquals(LocalDateTime.of(2024, 5, 1, 9, 7, 15), LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(result), zone))
        val clamped = withTimeOfDay(base, 99, 99, zone)
        assertEquals(LocalDateTime.of(2024, 5, 1, 23, 59, 15), LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(clamped), zone))
    }

    @Test
    fun copiedZoneIsLabelledAsCopiedOnlyWhenTheNeighbourOwnsIt() {
        val dubai = ZoneOffset.ofHours(4)
        assertEquals(ZoneInfo(dubai, ZoneSource.NEIGHBOUR), zoneForNeighbour(ZoneInfo(dubai, ZoneSource.FILE)))
        assertEquals(ZoneInfo(dubai, ZoneSource.INFERRED), zoneForNeighbour(ZoneInfo(dubai, ZoneSource.INFERRED)))
        assertEquals(ZoneInfo(zone, ZoneSource.DEVICE), zoneForNeighbour(ZoneInfo(zone, ZoneSource.DEVICE)))
    }

    @Test
    fun dayDropKeepsShownTimeOfDayAcrossZones() {
        // Shown at 14:00 Dubai time; after the move it will be shown in Warsaw time, still at 14:00.
        val dubai = ZoneOffset.ofHours(4)
        val dragged = LocalDateTime.of(2024, 5, 1, 14, 0, 0).atOffset(dubai).toInstant().toEpochMilli()
        val result = timeOnDay(dragged, LocalDate.of(2024, 6, 10), dubai, zone)
        assertEquals(LocalDateTime.of(2024, 6, 10, 14, 0, 0), LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(result), zone))
    }

    @Test
    fun dayDropUsesTheFilesOwnZone() {
        val tokyo = ZoneOffset.ofHours(9)
        val dragged = LocalDateTime.of(2024, 5, 1, 23, 30, 0).atOffset(tokyo).toInstant().toEpochMilli()
        val result = timeOnDay(dragged, LocalDate.of(2024, 6, 10), tokyo)
        assertEquals(LocalDateTime.of(2024, 6, 10, 23, 30, 0), LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(result), tokyo))
    }

    // ---- the zone a date from a file name is read in --------------------------------------------

    private val japan = ZoneOffset.ofHours(9)
    private val t0 = 1_714_557_600_000L // 2024-05-01T10:00:00Z
    private val hour = 3_600_000L

    private fun camera(key: String, at: Long, offset: ZoneOffset? = japan) = ZoneCandidate(key, at, offset, ZoneCandidate.Kind.PHOTO)
    private fun undated(key: String, at: Long) = ZoneCandidate(key, at, null, ZoneCandidate.Kind.UNDATED)

    @Test
    fun aNameDateInARunOfUndatedFilesTakesTheZoneOfTheCameraPhotoBesideTheRun() {
        // Three pictures saved from a chat between two camera photos of a trip. The one in the
        // middle has only undated neighbours, which are shown in the device zone.
        val zones = ZoneResolver.resolve(
            listOf(
                camera("before", t0),
                undated("first", t0 + hour),
                undated("middle", t0 + 2 * hour),
                undated("last", t0 + 3 * hour),
                camera("after", t0 + 4 * hour),
            ),
            zone,
        )

        assertEquals(ZoneInfo(zone, ZoneSource.DEVICE), zones.zoneOf("first"))
        assertEquals(ZoneInfo(zone, ZoneSource.DEVICE), zones.zoneOf("last"))
        assertEquals(ZoneInfo(japan, ZoneSource.NEIGHBOUR), zoneForNameDate(zones, t0 + 2 * hour))
    }

    @Test
    fun aNameDateTakesTheZoneOfTheNearerOfTwoFiles() {
        val dubai = ZoneOffset.ofHours(4)
        val zones = ZoneResolver.resolve(listOf(camera("dubai", t0, dubai), camera("tokyo", t0 + 10 * hour)), zone)

        assertEquals(ZoneInfo(dubai, ZoneSource.NEIGHBOUR), zoneForNameDate(zones, t0 + 4 * hour))
        assertEquals(ZoneInfo(japan, ZoneSource.NEIGHBOUR), zoneForNameDate(zones, t0 + 6 * hour))
    }

    @Test
    fun aNameDateBesideADatedPhotoWithoutAZoneIsReadInTheDeviceZone() {
        // That photo's local time is shown as it is, so the name's local time lands next to it.
        val zones = ZoneResolver.resolve(listOf(camera("plain", t0 + hour, offset = null), camera("far", t0 + 30 * hour)), zone)

        assertEquals(ZoneInfo(zone, ZoneSource.DEVICE), zoneForNameDate(zones, t0))
    }

    @Test
    fun aNameDateFarFromEveryFileWithAZoneIsReadInTheDeviceZone() {
        // A picture saved at home months after the trip must not be read in the trip's zone.
        val zones = ZoneResolver.resolve(listOf(camera("trip", t0), undated("home", t0 + ZoneResolver.MAX_GAP_MILLIS + hour)), zone)

        assertEquals(ZoneInfo(japan, ZoneSource.NEIGHBOUR), zoneForNameDate(zones, t0 + ZoneResolver.MAX_GAP_MILLIS - hour))
        assertEquals(ZoneInfo(zone, ZoneSource.DEVICE), zoneForNameDate(zones, t0 + ZoneResolver.MAX_GAP_MILLIS + hour))
        assertEquals(ZoneInfo(zone, ZoneSource.DEVICE), zoneForNameDate(ZoneResolver.empty(zone), t0))
    }

    // ---- a video that borrows its zone ----------------------------------------------------------

    private val gulf = ZoneOffset.ofHours(4)

    private fun utc(day: Int, hour: Int, minute: Int = 0, second: Int = 0): Long =
        LocalDateTime.of(2024, 6, day, hour, minute, second).toInstant(ZoneOffset.UTC).toEpochMilli()

    private fun shownAt(landed: Pair<Long, ZoneInfo>): LocalDateTime =
        LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(landed.first), landed.second.zone)

    /** Eight in the morning of the tenth of June, wherever that is. */
    private val eight: (ZoneId) -> Long = { LocalDateTime.of(2024, 6, 10, 8, 0).atZone(it).toInstant().toEpochMilli() }

    @Test
    fun aBorrowedZoneIsTheOneAtTheInstantThatIsWrittenNotAtTheFirstGuess() {
        // A photo from Dubai at 03:00 UTC, one from Tokyo at 07:00 UTC. Read in the device zone,
        // 08:00 is nearest the Tokyo photo; 08:00 Tokyo time is nearest the Dubai one; and 08:00
        // Dubai time stays with it.
        val zones = ZoneResolver.resolve(listOf(camera("dubai", utc(10, 3), gulf), camera("tokyo", utc(10, 7))), zone)

        val landed = settleBorrowedZone(zones, zone, eight)

        assertEquals(utc(10, 4) to ZoneInfo(gulf, ZoneSource.INFERRED), landed)
        assertEquals(LocalDateTime.of(2024, 6, 10, 8, 0), shownAt(landed))
        assertEquals("the zone the timeline shows it in after the write", zones.inferAt(landed.first), landed.second)
    }

    @Test
    fun aBorrowedZoneThatHoldsAtTheFirstGuessIsKept() {
        val zones = ZoneResolver.resolve(listOf(camera("dubai", utc(10, 9), gulf)), zone)

        assertEquals(utc(10, 4) to ZoneInfo(gulf, ZoneSource.INFERRED), settleBorrowedZone(zones, zone, eight))
        // With nothing to borrow from, it is the device zone.
        assertEquals(utc(10, 6) to ZoneInfo(zone, ZoneSource.DEVICE), settleBorrowedZone(ZoneResolver.empty(zone), zone, eight))
    }

    @Test
    fun whereNoZoneAgreesWithItselfThePreviewShowsWhatTheTimelineWill() {
        // 08:00 Dubai time is nearest the Tokyo photo, and 08:00 Tokyo time nearest the Dubai one.
        val zones = ZoneResolver.resolve(listOf(camera("dubai", utc(9, 22), gulf), camera("tokyo", utc(10, 5))), zone)

        val landed = settleBorrowedZone(zones, zone, eight)

        assertEquals("the zone the timeline shows it in after the write", zones.inferAt(landed.first), landed.second)
        assertEquals(utc(10, 4) to ZoneInfo(japan, ZoneSource.INFERRED), landed)
        assertEquals("not the time asked for, and said so", LocalDateTime.of(2024, 6, 10, 13, 0), shownAt(landed))
    }

    // ---- a drop that changes nothing -------------------------------------------------------

    private fun at(month: Int, second: Int = 5): Long = LocalDateTime.of(2024, month, 10, 12, 0, second).toInstant(ZoneOffset.UTC).toEpochMilli()

    private val berlin: ZoneId = ZoneId.of("Europe/Berlin")
    private val tokyo: ZoneId = ZoneId.of("Asia/Tokyo")

    @Test
    fun theSameSecondAtTheSameOffsetLeavesTheDateAsItIs() {
        val june = at(6)

        assertTrue(leavesDateAsItIs(june, zone, june, zone))
        assertTrue("the fraction of a second is not written", leavesDateAsItIs(june + 400, zone, june + 999, zone))
        assertTrue("another name for the same offset", leavesDateAsItIs(june, zone, june, berlin))
    }

    @Test
    fun theSameSecondAtAnotherOffsetIsAChange() {
        val june = at(6)
        val january = at(1)
        val summerTime: ZoneId = ZoneOffset.ofHours(2)

        // Beside a photo from Tokyo taken a second earlier: the same moment, seven hours on in local time.
        assertFalse(leavesDateAsItIs(june, zone, june, tokyo))
        // The offset that counts is the one at that moment.
        assertTrue(leavesDateAsItIs(june, zone, june, summerTime))
        assertFalse(leavesDateAsItIs(january, zone, january, summerTime))
    }

    @Test
    fun anotherSecondIsAChangeAndSoIsADateForAFileThatHasNone() {
        val june = at(6)

        assertFalse(leavesDateAsItIs(june, zone, june + 1000, zone))
        assertFalse(leavesDateAsItIs(june, zone, june - 1, zone))
        assertFalse(leavesDateAsItIs(null, zone, june, zone))
    }

    @Test
    fun aSecondBefore1970IsCutOffTheSameWay() {
        assertTrue(leavesDateAsItIs(-1L, zone, -1000L, zone))
        assertFalse(leavesDateAsItIs(-1L, zone, 0L, zone))
        // And the other way round: whichever of the two has the fraction.
        assertTrue(leavesDateAsItIs(-1000L, zone, -1L, zone))
        assertFalse(leavesDateAsItIs(0L, zone, -1L, zone))
    }

    @Test
    fun aFileThatKeepsItsZoneHasTheTimeOfDaySetInIt() {
        val proposed = utc(10, 4, 0, 7)
        val own = ZoneInfo(gulf, ZoneSource.FILE)

        assertEquals(utc(10, 12, 20, 7) to own, proposalAt(proposed, own, 16, 20, borrowFrom = null))
    }

    @Test
    fun movingTheTimeOfDayOfABorrowedZoneOverToOtherPhotosBorrowsTheirs() {
        val zones = ZoneResolver.resolve(listOf(camera("dubai", utc(10, 3), gulf), camera("tokyo", utc(10, 7))), zone)
        val proposed = utc(10, 4, 0, 7) // 08:00:07 in Dubai
        val shownIn = ZoneInfo(gulf, ZoneSource.INFERRED)

        // Left alone, or moved within reach of the Dubai photo, it keeps the zone.
        assertEquals(proposed to shownIn, proposalAt(proposed, shownIn, 8, 0, zones))
        assertEquals(utc(10, 2, 30, 7) to shownIn, proposalAt(proposed, shownIn, 6, 30, zones))
        // 16:20 in Dubai is 12:20 UTC, nearest the Tokyo photo, where it would show 21:20.
        val moved = proposalAt(proposed, shownIn, 16, 20, zones)
        assertEquals(utc(10, 7, 20, 7) to ZoneInfo(japan, ZoneSource.INFERRED), moved)
        assertEquals(LocalDateTime.of(2024, 6, 10, 16, 20, 7), shownAt(moved))
    }
}
