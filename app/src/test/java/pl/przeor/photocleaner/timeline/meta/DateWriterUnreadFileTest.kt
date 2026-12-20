package pl.przeor.photocleaner.timeline.meta

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.przeor.photocleaner.timeline.meta.MetadataReader.CaptureDate
import pl.przeor.photocleaner.timeline.meta.MetadataReader.FileMetadata
import pl.przeor.photocleaner.timeline.model.CameraInfo
import java.time.ZoneOffset

/**
 * A file the scan could not read is shown like one without a date. Before a date goes into it,
 * it is read again, and what that read says decides whether anything is written.
 */
class DateWriterUnreadFileTest {
    private val dated = FileMetadata(CaptureDate(1_714_557_600_000L, ZoneOffset.ofHours(2)), CameraInfo.EMPTY)

    @Test
    fun `a file that reads now and has no date may be written to`() {
        assertNull(DateWriter.refusalOfAnUnreadFile("IMG_1.jpg", FileMetadata.EMPTY))
    }

    @Test
    fun `a date nobody has seen is not written over`() {
        val refusal = DateWriter.refusalOfAnUnreadFile("IMG_1.jpg", dated)

        // The view model tells this one apart: it then shows the date the file has.
        assertTrue(refusal is DateWriter.UnseenDateException)
        assertEquals(
            "IMG_1.jpg already has a date, which could not be read when the folder was scanned, so nothing was written to it",
            refusal!!.message,
        )
    }

    @Test
    fun `a date without a zone is a date all the same`() {
        val withoutZone = FileMetadata(CaptureDate(1_714_557_600_000L, null), CameraInfo.EMPTY)

        assertTrue(DateWriter.refusalOfAnUnreadFile("IMG_1.jpg", withoutZone) is DateWriter.UnseenDateException)
    }

    @Test
    fun `a file that still cannot be read is not written to either`() {
        val refusal = DateWriter.refusalOfAnUnreadFile("IMG_1.jpg", FileMetadata.UNREAD)

        // Nothing was found out about it, so there is no date to show.
        assertFalse(refusal is DateWriter.UnseenDateException)
        assertEquals(
            "IMG_1.jpg could not be read when the folder was scanned and cannot be read now, so nothing was written to it",
            refusal!!.message,
        )
    }
}
