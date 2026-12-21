package pl.przeor.photocleaner.timeline.meta

import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.przeor.photocleaner.timeline.meta.MetadataReader.CaptureDate
import pl.przeor.photocleaner.timeline.meta.MetadataReader.FileMetadata
import pl.przeor.photocleaner.timeline.model.CameraInfo
import pl.przeor.photocleaner.timeline.model.MediaItem
import java.io.IOException
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Before a date goes into a file, the file is read again, and what that read says decides whether
 * anything is written: only a file that holds what the list shows for it is written to.
 */
class DateWriterRefusalTest {
    private val may1 = 1_714_557_600_000L // 2024-05-01T10:00:00Z
    private val plus2: ZoneOffset = ZoneOffset.ofHours(2)

    /** A photo the scan read, and found to have no date. */
    private val undated = MediaItem(
        uri = Uri.parse("content://docs/IMG_1.jpg"),
        documentId = "IMG_1.jpg",
        name = "IMG_1.jpg",
        folder = "",
        mime = "image/jpeg",
        size = 1234,
        lastModified = 5678,
        isVideo = false,
        takenAt = null,
        nameDate = null,
    )

    /** The same photo, read and found to have a date with its zone. */
    private val dated = undated.copy(takenAt = may1, zoneOffset = plus2)

    /** The same photo, which the scan could not read: it is shown like [undated]. */
    private val unread = undated.copy(metadataRead = false)

    /** What the file says when it is read again. */
    private fun file(epochMillis: Long, offset: ZoneOffset? = null) = FileMetadata(CaptureDate(epochMillis, offset), CameraInfo.EMPTY)

    private fun assertUnseen(message: String, refusal: IOException?) {
        // The view model tells this one apart: it then shows what the file holds.
        assertTrue("the write went ahead, or was refused as something else: $refusal", refusal is DateWriter.UnseenDateException)
        assertEquals(message, refusal!!.message)
    }

    // --- a file the list shows as it was read ---------------------------------------------------

    @Test
    fun `a file that holds what the list shows may be written to`() {
        assertNull(DateWriter.refusal(undated, FileMetadata.EMPTY))
        assertNull(DateWriter.refusal(dated, file(may1, plus2)))
        assertNull(DateWriter.refusal(dated.copy(zoneOffset = null), file(may1)))
    }

    @Test
    fun `a date that came into the file after the list was made is not written over`() {
        // The list is what an earlier run remembered, and another app has dated the photo since.
        assertUnseen(
            "IMG_1.jpg has a date that the list does not show yet, so nothing was written to it",
            DateWriter.refusal(undated, file(may1, plus2)),
        )
        assertTrue("a date without a zone is a date all the same", DateWriter.refusal(undated, file(may1)) is DateWriter.UnseenDateException)
    }

    @Test
    fun `another date than the list shows is not written over`() {
        val message = "IMG_1.jpg has another date or time zone than the list shows, so nothing was written to it"

        assertUnseen(message, DateWriter.refusal(dated, file(may1 + 1_000, plus2)))
        assertUnseen(message, DateWriter.refusal(dated, file(may1 - 86_400_000, plus2)))
    }

    @Test
    fun `the same moment in another zone is not what the list shows`() {
        val message = "IMG_1.jpg has another date or time zone than the list shows, so nothing was written to it"

        assertUnseen(message, DateWriter.refusal(dated, file(may1, ZoneOffset.ofHours(9))))
        assertUnseen(message, DateWriter.refusal(dated, file(may1)))
        assertUnseen(message, DateWriter.refusal(dated.copy(zoneOffset = null), file(may1, plus2)))
    }

    @Test
    fun `a date that is gone from the file is not what the list shows either`() {
        assertUnseen(
            "IMG_1.jpg no longer has the date the list shows, so nothing was written to it",
            DateWriter.refusal(dated, FileMetadata.EMPTY),
        )
    }

    @Test
    fun `a file that cannot be read right now is not written to`() {
        for (item in listOf(undated, dated)) {
            val refusal = DateWriter.refusal(item, FileMetadata.UNREAD)

            // Nothing was found out about it, so there is nothing to show.
            assertFalse(refusal is DateWriter.UnseenDateException)
            assertEquals("IMG_1.jpg cannot be read right now, so nothing was written to it", refusal!!.message)
        }
    }

    @Test
    fun `a date the app wrote and could not read back is checked like any other`() {
        // The list shows what was written; the file is compared with that.
        val written = undated.withWrittenDate(may1, ZoneId.of("Europe/Warsaw"), zoneInFile = true)
        assertFalse(written.metadataRead)

        assertNull(DateWriter.refusal(written, file(may1, plus2)))
        assertUnseen(
            "IMG_1.jpg has another date or time zone than the list shows, so nothing was written to it",
            DateWriter.refusal(written, file(may1 + 60_000, plus2)),
        )
        assertEquals(
            "IMG_1.jpg cannot be read right now, so nothing was written to it",
            DateWriter.refusal(written, FileMetadata.UNREAD)!!.message,
        )
    }

    // --- a file the scan could not read: shown like one without a date --------------------------

    @Test
    fun `an unread file that reads now and has no date may be written to`() {
        assertNull(DateWriter.refusal(unread, FileMetadata.EMPTY))
    }

    @Test
    fun `a date nobody has seen is not written over`() {
        assertUnseen(
            "IMG_1.jpg already has a date, which could not be read when the folder was scanned, so nothing was written to it",
            DateWriter.refusal(unread, file(may1, plus2)),
        )
        assertTrue("a date without a zone is a date all the same", DateWriter.refusal(unread, file(may1)) is DateWriter.UnseenDateException)
    }

    @Test
    fun `an unread file that still cannot be read is not written to either`() {
        val refusal = DateWriter.refusal(unread, FileMetadata.UNREAD)

        assertFalse(refusal is DateWriter.UnseenDateException)
        assertEquals(
            "IMG_1.jpg could not be read when the folder was scanned and cannot be read now, so nothing was written to it",
            refusal!!.message,
        )
    }
}
