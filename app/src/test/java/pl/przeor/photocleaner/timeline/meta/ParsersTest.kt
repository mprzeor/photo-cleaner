package pl.przeor.photocleaner.timeline.meta

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.ZoneId
import java.time.ZoneOffset

class ParsersTest {
    private val warsaw: ZoneId = ZoneId.of("Europe/Warsaw")

    @Test
    fun exifDateRoundTrip() {
        val millis = 1_714_557_600_000L // 2024-05-01T10:00:00Z = 12:00 in Warsaw (CEST)
        assertEquals("2024:05:01 12:00:00", Parsers.formatExifDate(millis, warsaw))
        assertEquals("+02:00", Parsers.formatExifOffset(millis, warsaw))
        assertEquals(millis, Parsers.parseExifDate("2024:05:01 12:00:00", "+02:00", ZoneOffset.UTC))
        assertEquals(millis, Parsers.parseExifDate("2024:05:01 12:00:00", null, warsaw))
    }

    @Test
    fun exifDateRejectsPlaceholders() {
        assertNull(Parsers.parseExifDate("0000:00:00 00:00:00", null))
        assertNull(Parsers.parseExifDate("    :  :     :  :  ", null))
        assertNull(Parsers.parseExifDate("", null))
    }

    @Test
    fun videoDateFormats() {
        val millis = 1_714_557_600_000L
        assertEquals(millis, Parsers.parseVideoDate("20240501T100000.000Z"))
        assertEquals(millis, Parsers.parseVideoDate("2024-05-01T12:00:00+0200"))
        assertNull(Parsers.parseVideoDate("19040101T000000.000Z"))
    }

    @Test
    fun appleDateHasFixedLength() {
        assertEquals("2024-05-01T12:00:00+0200", Parsers.formatAppleDate(1_714_557_600_000L, warsaw))
        assertEquals(24, Parsers.formatAppleDate(0L, ZoneOffset.UTC).length)
    }

    @Test
    fun fileNameDates() {
        val expected = 1_714_557_600_000L
        assertEquals(expected, Parsers.dateFromFileName("IMG_20240501_120000.jpg", warsaw))
        assertEquals(expected, Parsers.dateFromFileName("VID20240501120000.mp4", warsaw))
        assertNull(Parsers.dateFromFileName("DSC_0042.JPG", warsaw))
        assertNull(Parsers.dateFromFileName("1234567890123456.jpg", warsaw))
    }

    @Test
    fun exifOffsets() {
        assertEquals(ZoneOffset.ofHours(2), Parsers.parseExifOffset("+02:00"))
        assertEquals(ZoneOffset.ofHoursMinutes(-5, -30), Parsers.parseExifOffset("-05:30"))
        assertNull(Parsers.parseExifOffset(null))
        assertNull(Parsers.parseExifOffset("   "))
        assertNull(Parsers.parseExifOffset("garbage"))
    }

    @Test
    fun offsetDateTimes() {
        val apple = Parsers.parseOffsetDateTime("2024-05-01T12:00:00+0200")!!
        assertEquals(1_714_557_600_000L, apple.toInstant().toEpochMilli())
        assertEquals(ZoneOffset.ofHours(2), apple.offset)
        val iso = Parsers.parseOffsetDateTime("2024-05-01T12:00:00+02:00")!!
        assertEquals(ZoneOffset.ofHours(2), iso.offset)
        assertNull(Parsers.parseOffsetDateTime("2024-05-01 12:00:00"))
    }

    @Test
    fun offsetDateTimesWithAFractionOfASecond() {
        // Half a second past noon in +02:00, with one to nine digits and both ways to write the zone.
        for (text in listOf(
            "2024-05-01T12:00:00.5+0200",
            "2024-05-01T12:00:00.50+0200",
            "2024-05-01T12:00:00.500+0200",
            "2024-05-01T12:00:00.500000+0200",
            "2024-05-01T12:00:00.500000000+0200",
            "2024-05-01T12:00:00.5+02:00",
            "2024-05-01T12:00:00.500000+02:00",
        )) {
            val parsed = Parsers.parseOffsetDateTime(text)
            assertNotNull(text, parsed)
            assertEquals(text, 1_714_557_600_500L, parsed!!.toInstant().toEpochMilli())
            assertEquals(text, ZoneOffset.ofHours(2), parsed.offset)
        }
        assertEquals(ZoneOffset.UTC, Parsers.parseOffsetDateTime("2024-05-01T10:00:00.500000Z")!!.offset)
        assertNull(Parsers.parseOffsetDateTime("2024-05-01T12:00:00.+0200")) // a point with nothing after it
        assertNull(Parsers.parseOffsetDateTime("2024-05-01T12:00:00.5")) // no zone at all
    }

    @Test
    fun fileNameLocalTimeIsZoneless() {
        assertEquals(java.time.LocalDateTime.of(2024, 5, 1, 12, 0, 0), Parsers.localDateTimeFromFileName("IMG_20240501_120000.jpg"))
        assertNull(Parsers.localDateTimeFromFileName("IMG_20241301_120000.jpg")) // month 13
        assertNull(Parsers.localDateTimeFromFileName("photo.jpg"))
    }

    @Test
    fun bareVideoOffsets() {
        assertEquals(ZoneOffset.ofHours(1), Parsers.parseVideoOffset("+0100"))
        assertEquals(ZoneOffset.ofHoursMinutes(-3, -30), Parsers.parseVideoOffset("-03:30"))
        assertEquals(ZoneOffset.UTC, Parsers.parseVideoOffset("Z"))
        assertEquals(ZoneOffset.ofHours(1), Parsers.parseVideoOffset("+0100\u0000"))
        assertNull(Parsers.parseVideoOffset("GMT+1"))
        assertNull(Parsers.parseVideoOffset(""))
        assertNull(Parsers.parseVideoOffset(null))
        assertEquals("+0200", Parsers.formatCompactOffset(1_714_557_600_000L, warsaw))
        assertEquals("+0000", Parsers.formatCompactOffset(1_714_557_600_000L, ZoneOffset.UTC))
    }

    @Test
    fun aDateBeforeTheEarliestTheReadersAcceptIsNotReadable() {
        val utc = ZoneOffset.UTC
        val tokyo = ZoneId.of("Asia/Tokyo")
        val newYork = ZoneId.of("America/New_York")
        val start1980 = 315_532_800_000L // 1980-01-01T00:00:00Z

        org.junit.Assert.assertTrue(Parsers.isReadableDate(start1980, utc))
        org.junit.Assert.assertFalse(Parsers.isReadableDate(start1980 - 1_000L, utc))
        // What an undated file with no modification time stands at on the timeline.
        org.junit.Assert.assertFalse(Parsers.isReadableDate(1_000L, utc))
        org.junit.Assert.assertFalse(Parsers.isReadableDate(-1_000L, utc))
        // EXIF holds the local time: 1979 in New York, although it is 1980 in UTC.
        org.junit.Assert.assertFalse(Parsers.isReadableDate(start1980, newYork))
        // A video header holds UTC: 1979 there, although it is already 1980 in Tokyo.
        org.junit.Assert.assertFalse(Parsers.isReadableDate(start1980 - 3_600_000L, tokyo))
        org.junit.Assert.assertTrue(Parsers.isReadableDate(start1980 + 5 * 3_600_000L, newYork))
        org.junit.Assert.assertTrue(Parsers.isReadableDate(1_714_557_600_000L, tokyo))
    }

    @Test
    fun aDateThatIsReadableIsOneTheExifAndVideoReadersTake() {
        // The two limits the check stands for.
        val start1980 = 315_532_800_000L
        assertNotNull(Parsers.parseExifDate("1980:01:01 00:00:00", "+00:00"))
        assertNull(Parsers.parseExifDate("1979:12:31 23:59:59", "+00:00"))
        assertEquals(start1980, Parsers.parseExifDate("1980:01:01 00:00:00", "+00:00"))
    }
}
