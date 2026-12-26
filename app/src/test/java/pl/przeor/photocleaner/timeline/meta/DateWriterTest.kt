package pl.przeor.photocleaner.timeline.meta

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import pl.przeor.photocleaner.files.FileTimes
import pl.przeor.photocleaner.files.MediaTypes
import pl.przeor.photocleaner.files.SafeWriter
import pl.przeor.photocleaner.timeline.model.MediaItem
import pl.przeor.photocleaner.timeline.scan.FolderScanner
import java.io.File
import java.io.IOException
import java.time.ZoneId
import java.time.ZoneOffset

/** A date written to a file on disk, and taken back. */
class DateWriterTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val shot = 1_600_000_000_000L
    private val may1 = 1_714_557_600_000L // 2024-05-01T10:00:00Z
    private val tokyo: ZoneId = ZoneOffset.ofHours(9)
    private val writer by lazy { SafeWriter(File(temp.root, "undo")) { _, _ -> FileTimes.Result.UPDATED } }

    /** The file as a scan finds it. */
    private fun item(name: String, bytes: ByteArray): MediaItem {
        val file = temp.newFile(name).also { it.writeBytes(bytes); it.setLastModified(shot) }
        val unread = MediaItem(
            file = file, folder = "", mime = MediaTypes.mimeOf(name), size = file.length(), lastModified = shot,
            isVideo = MediaTypes.isVideo(name), takenAt = null, nameDate = null,
        )
        return FolderScanner().reload(unread)
    }

    private fun photoWithoutDate() = javaClass.getResourceAsStream("/exif/photo.png")!!.use { it.readBytes() }

    @Test
    fun `photos and videos get the date in its zone, and are put back`() {
        // HEIC works like the first one; outside a phone nothing here can read its date (see [ExifInPlaceWriterTest]).
        val items = listOf(
            item("fields.jpg", ExifSamples.jpeg(ExifSamples.tiff())), // overwritten where they are
            item("undated.png", photoWithoutDate()), // written anew
            item("clip.mp4", Mp4Samples.file(Mp4DateWriter.toMp4Seconds(shot), utcOffset = "+0100")),
        )
        for (item in items) {
            val before = item.file.readBytes()

            val outcome = DateWriter.write(writer, item, may1, tokyo)

            val now = FolderScanner().reload(item)
            assertEquals(item.name, may1, now.takenAt)
            assertEquals(item.name, tokyo, now.zoneOffset)
            assertTrue(item.name, outcome.zoneStored && outcome.zoneInFile)
            assertEquals("Gallery dates videos by it", may1, item.file.lastModified())

            writer.undo(outcome.written)
            assertArrayEquals(item.name, before, item.file.readBytes())
            assertEquals(item.name, shot, item.file.lastModified())
        }
    }

    @Test
    fun `a file that holds another date than the list shows is not written to`() {
        val item = item("fields.jpg", ExifSamples.jpeg(ExifSamples.tiff()))
        val before = item.file.readBytes()

        assertThrows(DateWriter.UnseenDateException::class.java) { DateWriter.write(writer, item.copy(takenAt = null), may1, tokyo) }

        assertArrayEquals(before, item.file.readBytes())
    }

    @Test
    fun `a photo without a field for the date that cannot be given one stays as it is`() {
        val item = item("photo.heic", ExifSamples.heif(null))
        val before = item.file.readBytes()

        val failure = assertThrows(IOException::class.java) { DateWriter.write(writer, item, may1, tokyo) }

        assertFalse(failure is DateWriter.UnseenDateException)
        assertArrayEquals(before, item.file.readBytes())
        assertEquals(shot, item.file.lastModified())
    }
}
