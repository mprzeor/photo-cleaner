package pl.przeor.photocleaner.timeline.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.przeor.photocleaner.timeline.meta.Parsers
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.TimeZone

class MediaItemTest {
    private val written = 1_714_557_600_000L // 2024-05-01T10:00:00Z, summer time in Warsaw
    private val warsaw: ZoneId = ZoneId.of("Europe/Warsaw")

    private val undated = MediaItem(
        file = File("/IMG-1.jpg"),
        folder = "trip",
        mime = "image/jpeg",
        size = 1234,
        lastModified = 5678,
        isVideo = false,
        takenAt = null,
        nameDate = 42,
    )

    @Test
    fun `a file whose date was written shows that date and zone`() {
        val after = undated.withWrittenDate(written, warsaw, zoneInFile = true)

        assertEquals(undated.copy(takenAt = written, zoneOffset = ZoneOffset.ofHours(2), metadataRead = false), after)
        assertEquals(written, after.timelineTime)
        assertEquals(1234, after.size)
        assertEquals(5678, after.lastModified)
    }

    @Test
    fun `only a file that was not read and got no date since has an unknown date`() {
        val unread = undated.copy(metadataRead = false)

        assertTrue("it is shown without a date, and may well have one", unread.dateUnknown)
        assertFalse("read, and found to have none", undated.dateUnknown)
        assertFalse("read, and found to have one", undated.copy(takenAt = written).dateUnknown)
        // What the app wrote itself is known, though the file was not read again after it.
        assertFalse(undated.withWrittenDate(written, warsaw, zoneInFile = true).dateUnknown)
        assertFalse(unread.withWrittenDate(written, warsaw, zoneInFile = true).dateUnknown)
    }

    @Test
    fun `a zone the file has no field for is not claimed`() {
        val heic = undated.copy(zoneOffset = ZoneOffset.ofHours(9))

        assertEquals(null, undated.withWrittenDate(written, warsaw, zoneInFile = false).zoneOffset)
        assertEquals(ZoneOffset.ofHours(9), heic.withWrittenDate(written, warsaw, zoneInFile = false).zoneOffset)
        assertEquals(written, heic.withWrittenDate(written, warsaw, zoneInFile = false).takenAt)
    }

    @Test
    fun `only a video without a zone of its own borrows one from the files around it`() {
        val video = undated.copy(isVideo = true, mime = "video/mp4")

        assertTrue(video.borrowsZone)
        assertFalse(video.copy(zoneOffset = ZoneOffset.ofHours(9)).borrowsZone)
        assertFalse("a photo's time is local time", undated.borrowsZone)
    }

    @Test
    fun `a video that names no zone still borrows one after its date was written`() {
        val video = undated.copy(isVideo = true, mime = "video/mp4")

        // The write left no zone in the file, so none is shown as if it had been read from it:
        // the video would lend it to the files around it instead of borrowing theirs.
        val after = video.withWrittenDate(written, warsaw, zoneInFile = false)
        assertEquals(written, after.takenAt)
        assertEquals(null, after.zoneOffset)
        assertTrue(after.borrowsZone)

        // A video that names the zone of the write has it from then on.
        val named = video.withWrittenDate(written, warsaw, zoneInFile = true)
        assertEquals(ZoneOffset.ofHours(2), named.zoneOffset)
        assertFalse(named.borrowsZone)
    }

    private fun named(name: String, takenAt: Long?) =
        undated.copy(file = File("/$name"), takenAt = takenAt, zoneOffset = ZoneOffset.ofHours(2), nameDate = Parsers.dateFromFileName(name))

    @Test
    fun `a photo whose capture date is not the one in its name is marked`() {
        assertFalse(named("20240501_120000.jpg", written).dateDiffersFromName)
        assertFalse(named("IMG_20240501_120000_lr.jpg", written).dateDiffersFromName)
        assertTrue("another day", named("20240502_120000.jpg", written).dateDiffersFromName)
        assertTrue("another hour", named("20240501_110000.jpg", written).dateDiffersFromName)
        assertTrue(named("20240501_120100.jpg", written).dateDiffersFromName)
        assertFalse("less than a minute", named("20240501_120059.jpg", written).dateDiffersFromName)
    }

    @Test
    fun `the date and the name are compared as local times`() {
        val inTokyo = named("20240501_190000.jpg", written).copy(zoneOffset = ZoneOffset.ofHours(9))
        assertFalse(inTokyo.dateDiffersFromName)

        // Without a zone in the file its date was read in the zone of the phone, as the name was.
        val name = "20240501_120000.jpg"
        assertFalse(named(name, Parsers.dateFromFileName(name)).copy(zoneOffset = null).dateDiffersFromName)
    }

    @Test
    fun `an hour the phone's zone skips in spring is an hour like any other in another zone`() {
        val before = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("Europe/Warsaw"))
        try {
            val offset = ZoneOffset.ofHours(4)
            val takenAt = LocalDateTime.of(2026, 3, 29, 2, 30).toInstant(offset).toEpochMilli()
            assertFalse(named("20260329_023000.jpg", takenAt).copy(zoneOffset = offset).dateDiffersFromName)
        } finally {
            TimeZone.setDefault(before)
        }
    }

    @Test
    fun `there is nothing to compare without both dates, and videos are left out`() {
        assertFalse(named("20240502_120000.jpg", null).dateDiffersFromName)
        assertFalse(named("IMG-20240502-WA0001.jpg", written).dateDiffersFromName)
        assertFalse(named("20240502_120000.mp4", written).copy(isVideo = true).dateDiffersFromName)
    }

    @Test
    fun `a file with another name, or a photo with another date in it, is offered a new name`() {
        val dated = undated.copy(takenAt = written)

        assertEquals("20240501_120000.jpg", dated.cameraName(warsaw))
        assertEquals("no date in the metadata, whatever its name says", null, undated.cameraName(warsaw))
        assertEquals("20240501_120000.jpg", named("20240502_080000.jpg", written).cameraName(warsaw))
        assertEquals("20240501_120000_lr.jpg", named("20240502_080000_lr.jpg", written).cameraName(warsaw))
        assertEquals("the name fits the date", null, named("20240501_120001.jpg", written).cameraName(warsaw))
        assertEquals("not said of videos", null, named("20240502_080000.mp4", written).copy(isVideo = true).cameraName(warsaw))
    }
}
