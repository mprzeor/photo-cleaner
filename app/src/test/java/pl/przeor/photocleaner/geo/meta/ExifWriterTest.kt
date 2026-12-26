package pl.przeor.photocleaner.geo.meta

import androidx.exifinterface.media.ExifInterface
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import pl.przeor.photocleaner.geo.model.GpsData
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer

/**
 * Runs the real androidx.exifinterface on real JPEG and PNG files (see `android.util.Pair` in the
 * test sources for how that works on the JVM). This is the code that rewrites the user's photos.
 */
class ExifWriterTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val warsaw = GpsData(52.2297, 21.0122)

    /** A small real photo from the test resources: a JPEG saved by macOS (it already carries EXIF) or a plain PNG. */
    private fun photo(format: String): File = temp.newFile("photo.$format").also { file ->
        file.writeBytes(javaClass.getResourceAsStream("/exif/photo.$format")!!.use { it.readBytes() })
    }

    /**
     * Everything in the file that is not EXIF – for a JPEG all segments but the `Exif` APP1 one and
     * the compressed picture, for a PNG all chunks but `eXIf`. Writing a position must leave these
     * bytes exactly as they were.
     */
    private fun picture(file: File): ByteArray {
        val bytes = file.readBytes()
        val out = ByteArrayOutputStream()
        val buffer = ByteBuffer.wrap(bytes)
        if (String(bytes, 1, 3, Charsets.US_ASCII) == "PNG") {
            out.write(bytes, 0, 8)
            var pos = 8
            while (pos < bytes.size) {
                val length = buffer.getInt(pos) + 12
                if (String(bytes, pos + 4, 4, Charsets.US_ASCII) != "eXIf") out.write(bytes, pos, length)
                pos += length
            }
        } else {
            out.write(bytes, 0, 2)
            var pos = 2
            while (true) {
                val marker = bytes[pos + 1].toInt() and 0xFF
                if (marker == 0xDA) { // start of scan: the rest is the picture
                    out.write(bytes, pos, bytes.size - pos)
                    break
                }
                val length = (buffer.getShort(pos + 2).toInt() and 0xFFFF) + 2
                val isExif = marker == 0xE1 && String(bytes, pos + 4, 4, Charsets.US_ASCII) == "Exif"
                if (!isExif) out.write(bytes, pos, length)
                pos += length
            }
        }
        return out.toByteArray()
    }

    private fun prepared(original: File, gps: GpsData = warsaw, sourceTags: Map<String, String> = emptyMap()): File =
        File(temp.root, "copy.jpg").also { ExifWriter.write(original.copyTo(it, overwrite = true), gps, sourceTags) }

    @Test
    fun `the position goes into a jpeg and the picture itself is untouched`() {
        val original = photo("jpg")
        val before = original.readBytes()
        assertNull(ExifInterface(original.absolutePath).latLong)

        val work = prepared(original)

        val latLong = ExifInterface(work.absolutePath).latLong!!
        assertEquals(52.2297, latLong[0], 1e-6)
        assertEquals(21.0122, latLong[1], 1e-6)
        assertTrue(picture(original).size > 900)
        assertArrayEquals(picture(original), picture(work))
        assertArrayEquals("the original is only read", before, original.readBytes())
    }

    @Test
    fun `the position goes into a png and the picture itself is untouched`() {
        val original = photo("png")

        val work = prepared(original, GpsData(-33.8688, 151.2093))

        val latLong = ExifInterface(work.absolutePath).latLong!!
        assertEquals(-33.8688, latLong[0], 1e-6)
        assertEquals(151.2093, latLong[1], 1e-6)
        assertArrayEquals(original.readBytes(), picture(work))
    }

    @Test
    fun `tags the photo already has are kept, the capture date included`() {
        val original = photo("jpg")
        ExifInterface(original.absolutePath).apply {
            setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, "2024:05:01 10:00:00")
            setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, "+02:00")
            setAttribute(ExifInterface.TAG_MAKE, "TestCam")
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
            saveAttributes()
        }

        val exif = ExifInterface(prepared(original).absolutePath)

        assertNotNull(exif.latLong)
        assertEquals("2024:05:01 10:00:00", exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL))
        assertEquals("+02:00", exif.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL))
        assertEquals("TestCam", exif.getAttribute(ExifInterface.TAG_MAKE))
        assertEquals(ExifInterface.ORIENTATION_ROTATE_90, exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, 0))
        // Only the position was asked for: no date of any kind is added.
        assertNull(exif.getAttribute(ExifInterface.TAG_GPS_DATESTAMP))
        assertNull(exif.getAttribute(ExifInterface.TAG_GPS_TIMESTAMP))
    }

    @Test
    fun `position tags of a source photo are copied word for word`() {
        val source = mapOf(
            ExifInterface.TAG_GPS_LATITUDE to "52/1,13/1,469200/10000",
            ExifInterface.TAG_GPS_LATITUDE_REF to "N",
            ExifInterface.TAG_GPS_LONGITUDE to "21/1,0/1,439200/10000",
            ExifInterface.TAG_GPS_LONGITUDE_REF to "E",
            ExifInterface.TAG_GPS_ALTITUDE to "1135/10",
            ExifInterface.TAG_GPS_ALTITUDE_REF to "0",
        )
        assertEquals(ExifWriter.GPS_TAGS.toSet(), source.keys)

        // The position passed alongside is the one these tags give, as the scan read it from the source.
        val parsed = GpsData(52.0 + 13.0 / 60 + 46.92 / 3600, 21.0 + 43.92 / 3600, 113.5)
        val exif = ExifInterface(prepared(photo("jpg"), parsed, source).absolutePath)

        // Word for word: written from the parsed numbers the fractions would come out differently.
        for ((tag, value) in source) assertEquals(tag, value, exif.getAttribute(tag))
        assertEquals(52.0 + 13.0 / 60 + 46.92 / 3600, exif.latLong!![0], 1e-9)
        assertEquals(113.5, exif.getAltitude(0.0), 1e-9)
    }

    /** Where the source was, with what else its GPS block says about that one shot. */
    private val sourceShot = mapOf(
        ExifInterface.TAG_GPS_LATITUDE to "52/1,13/1,469200/10000",
        ExifInterface.TAG_GPS_LATITUDE_REF to "N",
        ExifInterface.TAG_GPS_LONGITUDE to "21/1,0/1,439200/10000",
        ExifInterface.TAG_GPS_LONGITUDE_REF to "E",
        ExifInterface.TAG_GPS_IMG_DIRECTION to "2715/10",
        ExifInterface.TAG_GPS_IMG_DIRECTION_REF to "T",
        ExifInterface.TAG_GPS_SPEED to "50/1",
        ExifInterface.TAG_GPS_SPEED_REF to "K",
        ExifInterface.TAG_GPS_DOP to "12/10",
        ExifInterface.TAG_GPS_DATESTAMP to "2024:05:01",
        ExifInterface.TAG_GPS_TIMESTAMP to "10:00:00",
        ExifInterface.TAG_DATETIME_ORIGINAL to "2024:05:01 12:00:00",
        ExifInterface.TAG_MAKE to "SourceCam",
    )
    private val sourcePlace = GpsData(52.0 + 13.0 / 60 + 46.92 / 3600, 21.0 + 43.92 / 3600)

    @Test
    fun `only where the source was is taken from it`() {
        // Which way that camera pointed, how fast it moved and how exact its fix was say nothing
        // about a photo that was merely taken at the same place.
        val exif = ExifInterface(prepared(photo("jpg"), sourcePlace, sourceShot).absolutePath)

        assertEquals("52/1,13/1,469200/10000", exif.getAttribute(ExifInterface.TAG_GPS_LATITUDE))
        assertEquals("21/1,0/1,439200/10000", exif.getAttribute(ExifInterface.TAG_GPS_LONGITUDE))
        for (tag in sourceShot.keys - ExifWriter.GPS_TAGS.toSet()) assertNull(tag, exif.getAttribute(tag))
    }

    @Test
    fun `what the photo says about its own shot stays as it is`() {
        val original = photo("jpg")
        ExifInterface(original.absolutePath).apply {
            setAttribute(ExifInterface.TAG_GPS_IMG_DIRECTION, "900/10")
            setAttribute(ExifInterface.TAG_GPS_IMG_DIRECTION_REF, "M")
            setAttribute(ExifInterface.TAG_GPS_SPEED, "3/1")
            setAttribute(ExifInterface.TAG_GPS_SPEED_REF, "N")
            setAttribute(ExifInterface.TAG_GPS_DOP, "25/10")
            saveAttributes()
        }

        val exif = ExifInterface(prepared(original, sourcePlace, sourceShot).absolutePath)

        assertEquals(sourcePlace.latitude, exif.latLong!![0], 1e-9)
        assertEquals("900/10", exif.getAttribute(ExifInterface.TAG_GPS_IMG_DIRECTION))
        assertEquals("M", exif.getAttribute(ExifInterface.TAG_GPS_IMG_DIRECTION_REF))
        assertEquals("3/1", exif.getAttribute(ExifInterface.TAG_GPS_SPEED))
        assertEquals("N", exif.getAttribute(ExifInterface.TAG_GPS_SPEED_REF))
        assertEquals("25/10", exif.getAttribute(ExifInterface.TAG_GPS_DOP))
    }

    @Test
    fun `written from the numbers alone the tags come out in the library's own form`() {
        // What makes the word-for-word test above mean something.
        val parsed = GpsData(52.0 + 13.0 / 60 + 46.92 / 3600, 21.0 + 43.92 / 3600, 113.5)
        val exif = ExifInterface(prepared(photo("jpg"), parsed).absolutePath)

        assertFalse("52/1,13/1,469200/10000" == exif.getAttribute(ExifInterface.TAG_GPS_LATITUDE))
        assertEquals(parsed.latitude, exif.latLong!![0], 1e-6)
    }

    @Test
    fun `a position that appeared in the photo since the scan gives way to the requested one`() {
        // Another app wrote one meanwhile, or the scan could not read it: the user confirmed Warsaw for this file.
        val original = photo("jpg")
        ExifInterface(original.absolutePath).apply {
            setLatLong(48.8566, 2.3522)
            saveAttributes()
        }

        val latLong = ExifInterface(prepared(original).absolutePath).latLong!!

        assertEquals(52.2297, latLong[0], 1e-6)
        assertEquals(21.0122, latLong[1], 1e-6)
    }

    @Test
    fun `source tags that give another place than the requested one give way to it`() {
        val paris = mapOf(
            ExifInterface.TAG_GPS_LATITUDE to "48/1,51/1,237600/10000",
            ExifInterface.TAG_GPS_LATITUDE_REF to "N",
            ExifInterface.TAG_GPS_LONGITUDE to "2/1,21/1,79200/10000",
            ExifInterface.TAG_GPS_LONGITUDE_REF to "E",
        )

        val latLong = ExifInterface(prepared(photo("jpg"), warsaw, paris).absolutePath).latLong!!

        assertEquals(52.2297, latLong[0], 1e-6)
        assertEquals(21.0122, latLong[1], 1e-6)
    }

    @Test
    fun `a position on the other side of the equator or the prime meridian is not taken for the requested one`() {
        // Same numbers, other hemisphere: the reference letters count, each of them.
        val original = photo("jpg")
        for ((latitude, longitude) in listOf(-52.2297 to 21.0122, 52.2297 to -21.0122, -52.2297 to -21.0122)) {
            ExifInterface(original.absolutePath).apply {
                setLatLong(latitude, longitude)
                saveAttributes()
            }

            val latLong = ExifInterface(prepared(original).absolutePath).latLong!!

            assertEquals(52.2297, latLong[0], 1e-6)
            assertEquals(21.0122, latLong[1], 1e-6)
        }
    }

    @Test
    fun `an altitude that comes with the position replaces another one in the photo`() {
        val original = photo("jpg")
        ExifInterface(original.absolutePath).apply {
            setLatLong(0.0, 0.0)
            setAltitude(35.0)
            saveAttributes()
        }

        val exif = ExifInterface(prepared(original, GpsData(52.2297, 21.0122, 120.0)).absolutePath)

        assertEquals(120.0, exif.getAltitude(0.0), 1e-6)
    }

    @Test
    fun `source tags that hold no usable position fall back to the parsed one`() {
        val source = mapOf(
            ExifInterface.TAG_GPS_LATITUDE to "0/1,0/1,0/1",
            ExifInterface.TAG_GPS_LATITUDE_REF to "N",
            ExifInterface.TAG_GPS_LONGITUDE to "0/1,0/1,0/1",
            ExifInterface.TAG_GPS_LONGITUDE_REF to "E",
        )

        val latLong = ExifInterface(prepared(photo("jpg"), warsaw, source).absolutePath).latLong!!

        assertEquals(52.2297, latLong[0], 1e-6)
        assertEquals(21.0122, latLong[1], 1e-6)
    }

    @Test
    fun `an altitude chosen with the position is written too`() {
        val exif = ExifInterface(prepared(photo("jpg"), GpsData(52.2297, 21.0122, 120.0)).absolutePath)

        assertEquals(120.0, exif.getAltitude(0.0), 1e-6)
    }

    @Test
    fun `a position of 0,0 already in the photo is replaced`() {
        val original = photo("jpg")
        ExifInterface(original.absolutePath).apply {
            setLatLong(0.0, 0.0)
            saveAttributes()
        }

        val latLong = ExifInterface(prepared(original).absolutePath).latLong!!

        assertEquals(52.2297, latLong[0], 1e-6)
        assertEquals(21.0122, latLong[1], 1e-6)
    }

    @Test
    fun `a place next to 0,0 is written over the 0,0 that stands for none`() {
        // Within the tolerance of 0,0 – and still not the same thing: 0,0 is read as no position at all.
        val original = photo("jpg")
        ExifInterface(original.absolutePath).apply {
            setLatLong(0.0, 0.0)
            saveAttributes()
        }

        val latLong = ExifInterface(prepared(original, GpsData(0.000001, 0.0)).absolutePath).latLong!!

        assertEquals(0.000001, latLong[0], 1e-9)
        assertFalse(GpsData(latLong[0], latLong[1]).isZero)
    }

    @Test
    fun `0,0 itself is not written as a position`() {
        val original = photo("jpg")
        try {
            prepared(original, GpsData(0.0, 0.0))
            throw AssertionError("expected failure")
        } catch (e: IOException) {
            assertTrue(e.message, e.message!!.contains("no position"))
        }
        assertArrayEquals("nothing was written", original.readBytes(), File(temp.root, "copy.jpg").readBytes())
    }

    @Test
    fun `an altitude left in the photo does not stay with a position that has none`() {
        // 0,0 with an altitude: the photo is offered for fixing, and the altitude is not of the new place.
        val original = photo("jpg")
        for (stale in listOf(35.0, -35.0)) {
            ExifInterface(original.absolutePath).apply {
                setLatLong(0.0, 0.0)
                setAltitude(stale)
                saveAttributes()
            }

            val exif = ExifInterface(prepared(original).absolutePath)

            assertEquals(52.2297, exif.latLong!![0], 1e-6)
            assertFalse(exif.hasAttribute(ExifInterface.TAG_GPS_ALTITUDE))
            assertNull(exif.getAttribute(ExifInterface.TAG_GPS_ALTITUDE_REF))
            assertEquals("what the next scan reads from it", warsaw, MetadataReader.readGps(exif))
        }
    }

    @Test
    fun `an altitude below sea level left in the photo does not turn the new one upside down`() {
        val original = photo("jpg")
        ExifInterface(original.absolutePath).apply {
            setLatLong(0.0, 0.0)
            setAltitude(-35.0)
            saveAttributes()
        }
        // A source whose altitude comes without the tag that says "above sea level".
        val source = mapOf(ExifInterface.TAG_GPS_ALTITUDE to "1200/10")

        val exif = ExifInterface(prepared(original, GpsData(52.2297, 21.0122, 120.0), source).absolutePath)

        assertEquals(120.0, exif.getAltitude(0.0), 1e-6)
    }

    @Test
    fun `a photo holds a position only with the same altitude, or none when none was asked for`() {
        val file = photo("jpg")
        ExifInterface(file.absolutePath).apply {
            setLatLong(warsaw.latitude, warsaw.longitude)
            setAltitude(35.0)
            saveAttributes()
        }
        val withAltitude = ExifInterface(file.absolutePath)

        assertTrue(ExifWriter.holds(withAltitude, warsaw.copy(altitude = 35.0)))
        assertFalse(ExifWriter.holds(withAltitude, warsaw.copy(altitude = 120.0)))
        assertFalse("an altitude nobody asked for", ExifWriter.holds(withAltitude, warsaw))
        assertFalse(ExifWriter.holds(withAltitude, GpsData(48.8566, 2.3522, 35.0)))

        val plain = ExifInterface(prepared(file).absolutePath)
        assertTrue(ExifWriter.holds(plain, warsaw))
        assertFalse("an altitude that is not there", ExifWriter.holds(plain, warsaw.copy(altitude = 35.0)))
    }

    @Test
    fun `0,0 in a photo holds no position, not even one right next to it`() {
        val file = photo("jpg")
        ExifInterface(file.absolutePath).apply {
            setLatLong(0.0, 0.0)
            saveAttributes()
        }

        assertFalse(ExifWriter.holds(ExifInterface(file.absolutePath), GpsData(0.000001, 0.0)))
        assertFalse(ExifWriter.holds(ExifInterface(file.absolutePath), GpsData(0.0, 0.0)))
    }

    @Test
    fun `a file that is not a picture is refused`() {
        val notAPicture = temp.newFile("notes.jpg").also { it.writeText("these are not the bytes of a photo") }
        try {
            prepared(notAPicture)
            throw AssertionError("expected failure")
        } catch (e: IOException) {
            assertFalse(e.message.isNullOrBlank())
        }
        assertEquals("these are not the bytes of a photo", notAPicture.readText())
    }
}
