package pl.przeor.photocleaner.timeline.ui

import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Test
import pl.przeor.photocleaner.timeline.model.MediaItem
import pl.przeor.photocleaner.timeline.model.ZoneInfo
import pl.przeor.photocleaner.timeline.model.ZoneResolver
import pl.przeor.photocleaner.timeline.model.ZoneSource
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit

class TimelineEntriesTest {
    private val device: ZoneId = ZoneId.of("Europe/Warsaw")
    private val tokyo = ZoneOffset.ofHours(9)
    private val t0 = 1_714_557_600_000L // 2024-05-01T10:00:00Z
    private val minute = TimeUnit.MINUTES.toMillis(1)

    private fun item(name: String, takenAt: Long?, nameDate: Long? = null, offset: ZoneOffset? = null) = MediaItem(
        uri = Uri.parse("content://docs/$name"),
        documentId = name,
        name = name,
        folder = "",
        mime = "image/jpeg",
        size = 1,
        lastModified = 0,
        isVideo = false,
        takenAt = takenAt,
        nameDate = nameDate,
        zoneOffset = offset,
    )

    /** The instant a file name saying [hour]:[minute] on that day stands for (file names are read in the device zone). */
    private fun named(hour: Int, minute: Int): Long = LocalDateTime.of(2024, 5, 1, hour, minute).atZone(device).toInstant().toEpochMilli()

    // A trip to Japan: two camera photos that carry their zone (19:00 and 20:00 there), and two
    // pictures without a date whose file names say 19:30 and 23:00. The timeline orders by the
    // time of day each file shows, so the first one sits between the camera photos.
    private val camera1 = item("camera1.jpg", t0, offset = tokyo)
    private val undated1 = item("IMG-20240501-193000.jpg", null, nameDate = named(19, 30))
    private val camera2 = item("camera2.jpg", t0 + 60 * minute, offset = tokyo)
    private val undated2 = item("IMG-20240501-230000.jpg", null, nameDate = named(23, 0))
    private val folder = listOf(camera1, undated1, camera2, undated2)
    private val zones = ZoneResolver.forItems(folder, device)

    @Test
    fun `a file-name date borrows the zone of the nearest file of the folder`() {
        val entries = buildEntries(folder, newestFirst = false, zones = zones)

        assertEquals(
            listOf(camera1.key, undated1.key, camera2.key, undated2.key),
            entries.filterIsInstance<TimelineEntry.Media>().map { it.key },
        )
        assertEquals(ZoneInfo(tokyo, ZoneSource.NEIGHBOUR), zoneForNameDate(zones, undated1.timelineTime))
    }

    @Test
    fun `the zone comes from the whole folder whatever the timeline shows`() {
        // With the "undated only" filter on, the grid shows files that carry no zone at all. The
        // zones still know the camera photos, so the answer is the same.
        val shown = buildEntries(listOf(undated1, undated2), newestFirst = false, zones = zones)

        assertEquals(listOf(undated1.key, undated2.key), shown.filterIsInstance<TimelineEntry.Media>().map { it.key })
        assertEquals(ZoneInfo(tokyo, ZoneSource.NEIGHBOUR), zoneForNameDate(zones, undated1.timelineTime))
    }

    @Test
    fun `in a folder of undated files alone there is no zone to borrow`() {
        val alone = ZoneResolver.forItems(listOf(undated1, undated2), device)

        assertEquals(ZoneInfo(device, ZoneSource.DEVICE), zoneForNameDate(alone, undated1.timelineTime))
    }
}
