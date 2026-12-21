package pl.przeor.photocleaner.geo.meta

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

class ParsersTest {
    private val utc = ZoneOffset.UTC

    @Test
    fun `iso6709 lat lon`() {
        val gps = Parsers.parseIso6709("+52.2297+021.0122/")
        assertNotNull(gps)
        assertEquals(52.2297, gps!!.latitude, 1e-9)
        assertEquals(21.0122, gps.longitude, 1e-9)
        assertNull(gps.altitude)
    }

    @Test
    fun `iso6709 with altitude and negative values`() {
        val gps = Parsers.parseIso6709("-33.8688+151.2093+120.500/")!!
        assertEquals(-33.8688, gps.latitude, 1e-9)
        assertEquals(151.2093, gps.longitude, 1e-9)
        assertEquals(120.5, gps.altitude!!, 1e-9)
    }

    @Test
    fun `iso6709 zero position is parsed but flagged`() {
        val gps = Parsers.parseIso6709("+00.0000+000.0000/")!!
        assertTrue(gps.isZero)
    }

    @Test
    fun `iso6709 rejects garbage`() {
        assertNull(Parsers.parseIso6709(null))
        assertNull(Parsers.parseIso6709(""))
        assertNull(Parsers.parseIso6709("Warsaw"))
        assertNull(Parsers.parseIso6709("+95.0000+021.0000/"))
    }

    @Test
    fun `coordinates typed by hand`() {
        val warsaw = Parsers.parseLatLon("52.2297, 21.0122")!!
        assertEquals(52.2297, warsaw.latitude, 1e-9)
        assertEquals(21.0122, warsaw.longitude, 1e-9)
        assertNull(warsaw.altitude)
        assertEquals(warsaw, Parsers.parseLatLon("52.2297,21.0122"))
        assertEquals(warsaw, Parsers.parseLatLon("  52.2297   21.0122 "))
        assertEquals(warsaw, Parsers.parseLatLon("+52.2297; 21.0122"))
        val sydney = Parsers.parseLatLon("-33.8688 151.2093")!!
        assertEquals(-33.8688, sydney.latitude, 1e-9)
        assertEquals(151.2093, sydney.longitude, 1e-9)
        assertEquals(10.0, Parsers.parseLatLon("10, -20")!!.latitude, 1e-9)
    }

    @Test
    fun `hand-typed coordinates reject what is not a position`() {
        assertNull(Parsers.parseLatLon(null))
        assertNull(Parsers.parseLatLon(""))
        assertNull(Parsers.parseLatLon("52.2297"))
        assertNull(Parsers.parseLatLon("Warsaw"))
        assertNull(Parsers.parseLatLon("52.2297, 21.0122, 100"))
        assertNull(Parsers.parseLatLon("52,2297 21,0122"))   // decimal commas are ambiguous
        assertNull(Parsers.parseLatLon("90.1, 10"))
        assertNull(Parsers.parseLatLon("10, 180.5"))
    }

    @Test
    fun `formatted coordinates read back`() {
        assertEquals("52.229700, 21.012200", Parsers.formatLatLon(52.2297, 21.0122))
        assertEquals("-33.868800, 151.209300", Parsers.formatLatLon(-33.8688, 151.2093))
        val back = Parsers.parseLatLon(Parsers.formatLatLon(-0.1234567, 179.9999994))!!
        assertEquals(-0.123457, back.latitude, 1e-9)
        assertEquals(179.999999, back.longitude, 1e-9)
    }

    @Test
    fun `exif date with and without offset`() {
        assertEquals(1714557600000L, Parsers.parseExifDate("2024:05:01 10:00:00", null, utc))
        assertEquals(1714550400000L, Parsers.parseExifDate("2024:05:01 10:00:00", "+02:00", utc))
        assertNull(Parsers.parseExifDate("0000:00:00 00:00:00", null, utc))
        assertNull(Parsers.parseExifDate(null, null, utc))
    }

    @Test
    fun `video date formats`() {
        assertEquals(1714557600000L, Parsers.parseVideoDate("20240501T100000.000Z", utc))
        assertEquals(1714557600000L, Parsers.parseVideoDate("20240501T100000Z", utc))
        assertEquals(1714550400000L, Parsers.parseVideoDate("2024-05-01T10:00:00+02:00", utc))
        assertNull(Parsers.parseVideoDate("19040101T000000.000Z", utc))
    }

    @Test
    fun `date from file name`() {
        assertEquals(1714557600000L, Parsers.dateFromFileName("20240501_100000 (0).jpg", utc))
        assertEquals(1714557600000L, Parsers.dateFromFileName("VID_20240501_100000.mp4", utc))
        assertNull(Parsers.dateFromFileName("IMG_1234.jpg", utc))
        assertNull(Parsers.dateFromFileName("20241301_100000.jpg", utc))
    }
}
