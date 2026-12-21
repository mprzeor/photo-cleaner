package pl.przeor.photocleaner.data.media

import androidx.exifinterface.media.ExifInterface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ExifReaderTest {

    @get:Rule
    val tmp = TemporaryFolder()

    // 2024-05-17 14:03:21 UTC
    private val may17 = 1_715_954_601_000L

    @Test
    fun `a date without an offset is read as UTC`() {
        assertEquals(may17, ExifReader.parseDateTime("2024:05:17 14:03:21", null, null))
        assertEquals(1_577_836_799_000L, ExifReader.parseDateTime("2019:12:31 23:59:59", null, null))
    }

    @Test
    fun `dashes in the date are accepted too`() {
        assertEquals(may17, ExifReader.parseDateTime("2024-05-17 14:03:21", null, null))
    }

    @Test
    fun `an offset turns local time into the exact moment`() {
        val hour = 3_600_000L
        assertEquals(may17 - 2 * hour, ExifReader.parseDateTime("2024:05:17 14:03:21", null, "+02:00"))
        assertEquals(may17 + 5 * hour + hour / 2, ExifReader.parseDateTime("2024:05:17 14:03:21", null, "-05:30"))
        assertEquals(may17, ExifReader.parseDateTime("2024:05:17 14:03:21", null, "+00:00"))
    }

    @Test
    fun `an offset that is not one is ignored`() {
        // More than 14 hours, no colon in the middle, no sign: the date is kept as it is written.
        assertEquals(may17, ExifReader.parseDateTime("2024:05:17 14:03:21", null, "+15:00"))
        assertEquals(may17, ExifReader.parseDateTime("2024:05:17 14:03:21", null, "+02.00"))
        assertEquals(may17, ExifReader.parseDateTime("2024:05:17 14:03:21", null, " 02:00"))
    }

    @Test
    fun `an unreadable offset makes the date unknown`() {
        assertNull(ExifReader.parseDateTime("2024:05:17 14:03:21", null, "+ab:cd"))
        assertNull(ExifReader.parseDateTime("2024:05:17 14:03:21", null, "+0200"))
        assertNull(ExifReader.parseDateTime("2024:05:17 14:03:21", null, ""))
    }

    @Test
    fun `sub-seconds are a decimal fraction of a second`() {
        assertEquals(may17 + 500, ExifReader.parseDateTime("2024:05:17 14:03:21", "5", null))
        assertEquals(may17 + 70, ExifReader.parseDateTime("2024:05:17 14:03:21", "07", null))
        assertEquals(may17 + 123, ExifReader.parseDateTime("2024:05:17 14:03:21", "123456", null))
        assertEquals(may17, ExifReader.parseDateTime("2024:05:17 14:03:21", "ab", null))
        assertEquals(may17, ExifReader.parseDateTime("2024:05:17 14:03:21", "", null))
    }

    @Test
    fun `offset and sub-seconds add up`() {
        assertEquals(may17 - 3_600_000L + 250, ExifReader.parseDateTime("2024:05:17 14:03:21", "25", "+01:00"))
    }

    @Test
    fun `no date, an all-zero date and text that is no date are unknown`() {
        assertNull(ExifReader.parseDateTime(null, "5", "+02:00"))
        assertNull(ExifReader.parseDateTime("0000:00:00 00:00:00", null, null))
        assertNull(ExifReader.parseDateTime("          ", null, null))
        assertNull(ExifReader.parseDateTime("17 May 2024", null, null))
        assertNull(ExifReader.parseDateTime("2024:05:17", null, null))
    }

    @Test
    fun `the original time wins over the digitized one and the plain date`() {
        val tags = mapOf(
            ExifInterface.TAG_DATETIME_ORIGINAL to "2024:05:17 14:03:21",
            ExifInterface.TAG_DATETIME_DIGITIZED to "2024:05:18 14:03:21",
            ExifInterface.TAG_DATETIME to "2024:05:19 14:03:21",
        )
        assertEquals(may17, ExifReader.takenAt(tags::get))
        assertEquals(may17 + DAY, ExifReader.takenAt((tags - ExifInterface.TAG_DATETIME_ORIGINAL)::get))
        assertEquals(may17 + 2 * DAY, ExifReader.takenAt(mapOf(ExifInterface.TAG_DATETIME to "2024:05:19 14:03:21")::get))
        assertNull(ExifReader.takenAt(emptyMap<String, String>()::get))
    }

    @Test
    fun `an unusable original time falls back to the next one`() {
        val tags = mapOf(
            ExifInterface.TAG_DATETIME_ORIGINAL to "0000:00:00 00:00:00",
            ExifInterface.TAG_DATETIME_DIGITIZED to "2024:05:18 14:03:21",
        )
        assertEquals(may17 + DAY, ExifReader.takenAt(tags::get))
    }

    @Test
    fun `each date uses its own sub-second and offset tags`() {
        val tags = mapOf(
            ExifInterface.TAG_DATETIME_DIGITIZED to "2024:05:17 14:03:21",
            ExifInterface.TAG_SUBSEC_TIME_DIGITIZED to "5",
            ExifInterface.TAG_OFFSET_TIME_DIGITIZED to "+01:00",
            // These belong to dates the file does not have and must not be applied.
            ExifInterface.TAG_SUBSEC_TIME_ORIGINAL to "9",
            ExifInterface.TAG_OFFSET_TIME_ORIGINAL to "-08:00",
            ExifInterface.TAG_OFFSET_TIME to "+09:00",
        )
        assertEquals(may17 - 3_600_000L + 500, ExifReader.takenAt(tags::get))
    }

    @Test
    fun `reads the date from a real file`() {
        val file = photo()
        ExifInterface(file.absolutePath).apply {
            setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, "2024:05:17 14:03:21")
            setAttribute(ExifInterface.TAG_SUBSEC_TIME_ORIGINAL, "25")
            setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, "+02:00")
            setAttribute(ExifInterface.TAG_DATETIME, "2020:01:01 00:00:00")
            saveAttributes()
        }
        assertEquals(may17 - 2 * 3_600_000L + 250, ExifReader.takenAt(ExifInterface(file.absolutePath)::getAttribute))
    }

    @Test
    fun `a real file without any date has none`() {
        assertNull(ExifReader.takenAt(ExifInterface(photo().absolutePath)::getAttribute))
    }

    private fun photo(): File = tmp.newFile("photo.jpg").apply {
        writeBytes(ExifReaderTest::class.java.getResourceAsStream("/exif/photo.jpg")!!.use { it.readBytes() })
    }

    private companion object {
        const val DAY = 86_400_000L
    }
}
