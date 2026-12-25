package pl.przeor.photocleaner.timeline.model

import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.przeor.photocleaner.timeline.scan.toCache
import java.time.ZoneId
import java.time.ZoneOffset

class MediaItemTest {
    private val written = 1_714_557_600_000L // 2024-05-01T10:00:00Z, summer time in Warsaw
    private val warsaw: ZoneId = ZoneId.of("Europe/Warsaw")

    private val undated = MediaItem(
        uri = Uri.parse("content://docs/IMG-1.jpg"),
        documentId = "IMG-1.jpg",
        name = "IMG-1.jpg",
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
    fun `a date the app wrote but could not read back is not remembered between scans`() {
        // A provider that lists no modification time gives the file the same size and time after
        // an in-place write, so nothing but this would make the next scan read it again.
        assertTrue(undated.metadataRead)

        val after = undated.withWrittenDate(written, warsaw, zoneInFile = true)

        assertFalse(after.metadataRead)
        assertEquals(emptyList<Any>(), listOf(after).toCache())
        assertEquals(1, listOf(undated).toCache().size)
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

    @Test
    fun `only a file with another name and a capture date is offered a new name`() {
        val dated = undated.copy(takenAt = written)

        assertEquals("20240501_120000.jpg", dated.cameraName(warsaw))
        assertEquals("no date in the metadata, whatever its name says", null, undated.cameraName(warsaw))
        // Never one named by the camera, also when the date differs: a name that is given up is
        // then never one this app gives to another file.
        assertEquals(null, dated.copy(name = "20240501_120001.jpg").cameraName(warsaw))
    }
}
