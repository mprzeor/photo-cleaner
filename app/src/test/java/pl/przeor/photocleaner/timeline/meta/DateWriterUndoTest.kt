package pl.przeor.photocleaner.timeline.meta

import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import pl.przeor.photocleaner.timeline.io.ContentDigest
import pl.przeor.photocleaner.timeline.meta.MetadataReader.CaptureDate
import pl.przeor.photocleaner.timeline.meta.MetadataReader.FileMetadata
import pl.przeor.photocleaner.timeline.model.CameraInfo
import pl.przeor.photocleaner.timeline.model.MediaItem
import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * What an undo checks before it writes – of a whole-file write, the copy it puts back; of an
 * in-place write, the date and zone the file gives now – and when it can be tried again.
 */
class DateWriterUndoTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val original = ByteArray(50_000) { (it * 7 % 251).toByte() }
    private val written = ByteArray(32) { 1 }

    private fun undo(copy: File = temp.newFile("1.orig").also { it.writeBytes(original) }) =
        DateWriter.Undo.Original(copy, written, ContentDigest.of(original.inputStream()))

    @Test
    fun `the copy that was put away passes`() {
        undo().requireIntact()
    }

    @Test
    fun `a copy that was cut short, changed or lost is not put back`() {
        val cutShort = temp.newFile("cut").also { it.writeBytes(original.copyOf(20_000)) }
        // The same length: only the content tells.
        val changed = temp.newFile("changed").also { it.writeBytes(original.copyOf().also { bytes -> bytes[30_000]++ }) }
        val lost = File(temp.root, "lost.orig")

        for (copy in listOf(cutShort, changed, lost)) {
            try {
                undo(copy).requireIntact()
                fail("${copy.name} passed")
            } catch (e: DamagedUndoException) {
                assertEquals("The copy of the original kept for the undo is damaged, so the file was left as it is", e.message)
            }
        }
    }

    @Test
    fun `a copy that cannot be read right now is not thereby damaged`() {
        val copy = temp.newFile("1.orig").also { it.writeBytes(original) }
        assumeTrue(copy.setReadable(false) && !copy.canRead())
        try {
            undo(copy).requireIntact()
            fail("an unreadable copy passed")
        } catch (e: DamagedUndoException) {
            fail("taken for damaged")
        } catch (e: IOException) {
            assertTrue(e.message, e.message!!.startsWith("The copy of the original kept for the undo cannot be read right now"))
        } finally {
            copy.setReadable(true)
        }
    }

    // --- an in-place write: the file still gives the date and zone the write left ---------------

    private val may1 = 1_714_557_600_000L // 2024-05-01T10:00:00Z
    private val plus2: ZoneOffset = ZoneOffset.ofHours(2)
    private val warsaw: ZoneId = ZoneId.of("Europe/Warsaw")
    private val tokyo: ZoneId = ZoneId.of("Asia/Tokyo")

    private val photo = MediaItem(
        uri = Uri.parse("content://docs/IMG_1.jpg"),
        documentId = "IMG_1.jpg",
        name = "IMG_1.jpg",
        folder = "",
        mime = "image/jpeg",
        size = 1234,
        lastModified = 5678,
        isVideo = false,
        takenAt = may1,
        nameDate = null,
    )
    private val video = photo.copy(name = "VID_1.mp4", mime = "video/mp4", isVideo = true)

    /** What the file gave once the write was in it, read on a device in Warsaw. */
    private fun left(epochMillis: Long = may1, offset: ZoneOffset? = plus2) = DateWriter.DateLeft(CaptureDate(epochMillis, offset), warsaw)

    /** What the file says when it is read again before the undo. */
    private fun says(epochMillis: Long, offset: ZoneOffset? = null) = FileMetadata(CaptureDate(epochMillis, offset), CameraInfo.EMPTY)

    /** The moment a photo that holds [local] and names no zone gives on a device set to [device]. */
    private fun momentOf(local: LocalDateTime, device: ZoneId): Long = local.atZone(device).toInstant().toEpochMilli()

    private fun assertChanged(refusal: IOException?) {
        // The view model tells this one apart: the undo is then gone for good.
        assertTrue("the undo went ahead, or was refused as something else: $refusal", refusal is FileChangedException)
    }

    @Test
    fun `a file that still gives the date and zone the write left is put back`() {
        assertNull(DateWriter.undoRefusal(photo, left(), says(may1, plus2), warsaw))
        // A file that names no zone, as the write left it.
        assertNull(DateWriter.undoRefusal(photo, left(offset = null), says(may1), warsaw))
        assertNull(DateWriter.undoRefusal(video, left(offset = null), says(may1), warsaw))
    }

    @Test
    fun `a file that gives another date now is not put back`() {
        // The write set the zone alone, so only the zone fields would be held against the file.
        // Another program has moved the time by an hour since: zone fields as they were left,
        // and a date that the undo would turn into one nobody has set.
        assertChanged(DateWriter.undoRefusal(photo, left(), says(may1 + 3_600_000L, plus2), warsaw))
        // One second is another date too, with a zone and without.
        assertChanged(DateWriter.undoRefusal(photo, left(), says(may1 + 1_000L, plus2), warsaw))
        assertChanged(DateWriter.undoRefusal(photo, left(offset = null), says(may1 + 1_000L), warsaw))
        assertChanged(DateWriter.undoRefusal(video, left(offset = null), says(may1 + 1_000L), warsaw))
    }

    @Test
    fun `a file that names another zone now, or none, is not put back`() {
        assertChanged(DateWriter.undoRefusal(photo, left(), says(may1, ZoneOffset.ofHours(1)), warsaw))
        assertChanged(DateWriter.undoRefusal(photo, left(), says(may1), warsaw))
        assertChanged(DateWriter.undoRefusal(photo, left(offset = null), says(may1, plus2), warsaw))
    }

    @Test
    fun `a file that has no date now is not put back`() {
        assertChanged(DateWriter.undoRefusal(photo, left(), FileMetadata.EMPTY, warsaw))
    }

    @Test
    fun `a file that cannot be read right now is not thereby changed`() {
        val refusal = DateWriter.undoRefusal(photo, left(), FileMetadata.UNREAD, warsaw)

        assertFalse("taken for changed", refusal is FileChangedException)
        assertEquals("IMG_1.jpg cannot be read right now, so its date was left as it is", refusal!!.message)
        // The card is out, say: the undo stays on offer.
        assertTrue(DateWriter.Undo.Patches(emptyList(), left()).stillPossibleAfter(refusal))
    }

    @Test
    fun `a photo without a zone field is known by its local time when the device has moved to another zone`() {
        // Such a photo holds "12:00" and nothing else. Read in Warsaw that is one moment, read
        // in Tokyo another, seven hours earlier – and the photo is the same.
        val noon = LocalDateTime.of(2024, 5, 1, 12, 0)
        val left = left(momentOf(noon, warsaw), offset = null)

        assertNull(DateWriter.undoRefusal(photo, left, says(momentOf(noon, tokyo)), tokyo))
        // Another local time is another date, wherever the device is.
        assertChanged(DateWriter.undoRefusal(photo, left, says(momentOf(noon.plusSeconds(1), tokyo)), tokyo))
        // The moment it gave in Warsaw, given in Tokyo, is another local time.
        assertChanged(DateWriter.undoRefusal(photo, left, says(momentOf(noon, warsaw)), tokyo))
    }

    @Test
    fun `a file that holds a moment is known by that moment wherever the device is`() {
        val noon = LocalDateTime.of(2024, 5, 1, 12, 0)

        // A video without a zone: its header counts seconds, which no zone of the device changes.
        val bare = left(momentOf(noon, warsaw), offset = null)
        assertNull(DateWriter.undoRefusal(video, bare, says(momentOf(noon, warsaw)), tokyo))
        assertChanged(DateWriter.undoRefusal(video, bare, says(momentOf(noon, tokyo)), tokyo))

        // A photo that names its zone, then or now.
        val zoned = left(momentOf(noon, warsaw), plus2)
        assertNull(DateWriter.undoRefusal(photo, zoned, says(momentOf(noon, warsaw), plus2), tokyo))
        assertChanged(DateWriter.undoRefusal(photo, zoned, says(momentOf(noon, tokyo), plus2), tokyo))
        assertChanged(DateWriter.undoRefusal(photo, bare, says(momentOf(noon, tokyo), ZoneOffset.ofHours(9)), tokyo))
    }

    @Test
    fun `an undo that failed before anything was written can be tried again`() {
        val whole = undo()
        val inPlace = DateWriter.Undo.Patches(emptyList())
        // The card is out; an earlier unfinished write is in the way.
        for (failure in listOf(IOException("no such document"), IllegalStateException("busy"))) {
            assertTrue(whole.stillPossibleAfter(failure))
            assertTrue(inPlace.stillPossibleAfter(failure))
        }
    }

    @Test
    fun `an undo that can never go through is not offered again`() {
        val whole = undo()
        val inPlace = DateWriter.Undo.Patches(emptyList())

        for (undo in listOf(whole, inPlace)) {
            assertFalse(undo.stillPossibleAfter(FileChangedException()))
            assertFalse(undo.stillPossibleAfter(DamagedUndoException()))
        }
    }

    @Test
    fun `an undo whose copy was handed to the journal is finished there, not here`() {
        val whole = undo()
        // The journal took the copy and the write was then cut short: it completes it on the next start.
        assertTrue(whole.file.delete())

        assertFalse(whole.stillPossibleAfter(IOException("Writing the file was interrupted")))
    }
}
