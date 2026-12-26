package pl.przeor.photocleaner.timeline.meta

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import pl.przeor.photocleaner.timeline.meta.ExifDateFields.Field
import pl.przeor.photocleaner.timeline.meta.ExifInPlaceWriter.Container
import pl.przeor.photocleaner.timeline.meta.ExifInPlaceWriter.Status
import pl.przeor.photocleaner.timeline.meta.ExifSamples.Entry
import pl.przeor.photocleaner.timeline.meta.ExifSamples.OLD_DATE
import pl.przeor.photocleaner.timeline.meta.Mp4Samples.ByteArrayTarget
import java.io.IOException
import java.nio.ByteBuffer
import java.time.ZoneId
import java.time.ZoneOffset

class ExifInPlaceWriterTest {
    private val millis = 1_714_557_600_000L // 2024-05-01T10:00:00Z
    private val tokyo: ZoneId = ZoneOffset.ofHours(9)
    private val warsaw: ZoneId = ZoneId.of("Europe/Warsaw")
    private val dateOnly = listOf(Entry(0x9003, OLD_DATE))

    private fun block(file: ByteArray, container: Container): ByteArray {
        val target = ByteArrayTarget(file)
        val found = (if (container == Container.JPEG) ExifLocator.inJpeg(target) else ExifLocator.inHeif(target))!!
        return file.copyOfRange(found.offset.toInt(), found.offset.toInt() + found.length)
    }

    // ---- locating the block ---------------------------------------------------------------

    @Test
    fun findsTheExifSegmentOfAJpeg() {
        val tiff = ExifSamples.tiff()
        for (file in listOf(ExifSamples.jpeg(tiff), ExifSamples.jpeg(tiff, xmpFirst = true), ExifSamples.jpeg(tiff, fillByte = true))) {
            assertArrayEquals(tiff, block(file, Container.JPEG))
        }
        assertNull(ExifLocator.inJpeg(ByteArrayTarget(ExifSamples.jpeg(null))))
        assertNull(ExifLocator.inJpeg(ByteArrayTarget(ExifSamples.jpeg(null, xmpFirst = true))))
        assertNull(ExifLocator.inJpeg(ByteArrayTarget(ExifSamples.heif(tiff))))
        assertNull(ExifLocator.inJpeg(ByteArrayTarget(ByteArray(3))))
    }

    @Test
    fun findsTheExifItemOfAHeifFile() {
        val tiff = ExifSamples.tiff(littleEndian = false)
        assertArrayEquals(tiff, block(ExifSamples.heif(tiff, ilocVersion = 0), Container.HEIF))
        assertArrayEquals(tiff, block(ExifSamples.heif(tiff, ilocVersion = 1), Container.HEIF))
        assertArrayEquals(tiff, block(ExifSamples.heif(tiff, inIdat = true), Container.HEIF))
        assertNull(ExifLocator.inHeif(ByteArrayTarget(ExifSamples.heif(null))))
        assertNull(ExifLocator.inHeif(ByteArrayTarget(Mp4Samples.file(0)))) // an MP4 has no item table
    }

    // ---- writing --------------------------------------------------------------------------

    @Test
    fun jpegDateIsOverwrittenWithoutTouchingAnythingElse() {
        val original = ExifSamples.jpeg(ExifSamples.tiff())
        val target = ByteArrayTarget(original.copyOf())
        val status = ExifInPlaceWriter.write(target, Container.JPEG, millis, tokyo, warsaw, requireExact = true).status

        assertEquals(Status.WRITTEN, status)
        assertEquals(original.size, target.data.size)
        val tiff = block(target.data, Container.JPEG)
        assertEquals("2024:05:01 19:00:00", ExifSamples.textOf(tiff, Field.DATE_TIME_ORIGINAL))
        assertEquals("2024:05:01 19:00:00", ExifSamples.textOf(tiff, Field.DATE_TIME))
        assertEquals("+09:00", ExifSamples.textOf(tiff, Field.OFFSET_TIME_ORIGINAL))
        assertEquals("000", ExifSamples.textOf(tiff, Field.SUBSEC_TIME_ORIGINAL))

        // Every changed byte lies inside the EXIF block; image data and the trailer are identical.
        val found = ExifLocator.inJpeg(ByteArrayTarget(original))!!
        val changed = original.indices.filter { original[it] != target.data[it] }
        assertTrue(changed.isNotEmpty() && changed.size < 100)
        assertTrue(changed.all { it >= found.offset && it < found.offset + found.length })
    }

    @Test
    fun jpegWithoutAnOffsetFieldIsLeftForTheRewriteUnlessTheDeviceZoneMatches() {
        val original = ExifSamples.jpeg(ExifSamples.tiff(exif = dateOnly))

        val untouched = ByteArrayTarget(original.copyOf())
        assertEquals(Status.NOT_EXACT, ExifInPlaceWriter.write(untouched, Container.JPEG, millis, tokyo, warsaw, requireExact = true).status)
        assertArrayEquals(original, untouched.data)

        val sameZone = ByteArrayTarget(original.copyOf())
        assertEquals(Status.WRITTEN, ExifInPlaceWriter.write(sameZone, Container.JPEG, millis, warsaw, warsaw, requireExact = true).status)
        assertEquals("2024:05:01 12:00:00", ExifSamples.textOf(block(sameZone.data, Container.JPEG), Field.DATE_TIME_ORIGINAL))
    }

    @Test
    fun whetherTheZoneWentInIsToldApartFromWhetherTheDateReadsBackExactly() {
        // With the field for it the zone is in the file, whatever zone the device is in.
        val withField = ExifInPlaceWriter.write(ByteArrayTarget(ExifSamples.jpeg(ExifSamples.tiff())), Container.JPEG, millis, tokyo, warsaw, requireExact = true)
        assertEquals(Status.WRITTEN, withField.status)
        assertTrue(withField.zoneStored)

        // Without it a date in the device zone reads back exactly – and the file still names no zone.
        for (container in Container.entries) {
            val tiff = ExifSamples.tiff(exif = dateOnly)
            val target = ByteArrayTarget(if (container == Container.JPEG) ExifSamples.jpeg(tiff) else ExifSamples.heif(tiff))
            val exact = ExifInPlaceWriter.write(target, container, millis, warsaw, warsaw, requireExact = container == Container.JPEG)
            assertEquals(Status.WRITTEN, exact.status)
            assertFalse("$container", exact.zoneStored)
            assertNull(ExifSamples.textOf(block(target.data, container), Field.OFFSET_TIME_ORIGINAL))
        }

        // And where nothing reads back exactly, or nothing was written, no zone went in either.
        val heif = ByteArrayTarget(ExifSamples.heif(ExifSamples.tiff(exif = dateOnly)))
        assertFalse(ExifInPlaceWriter.write(heif, Container.HEIF, millis, tokyo, warsaw, requireExact = false).zoneStored)
        val left = ByteArrayTarget(ExifSamples.jpeg(ExifSamples.tiff(exif = dateOnly)))
        assertFalse(ExifInPlaceWriter.write(left, Container.JPEG, millis, tokyo, warsaw, requireExact = true).zoneStored)
        assertFalse(ExifInPlaceWriter.write(ByteArrayTarget(ExifSamples.jpeg(null)), Container.JPEG, millis, tokyo, warsaw, requireExact = true).zoneStored)
    }

    @Test
    fun filesWithoutUsableDateFieldsAreNotTouched() {
        val files = listOf(
            ExifSamples.jpeg(null),
            ExifSamples.jpeg(ExifSamples.tiff(ifd0 = emptyList(), exif = emptyList())),
            ExifSamples.jpeg(ExifSamples.tiff(exif = listOf(Entry(0x9003, "2020:01:02", count = 11)))),
            ExifSamples.jpeg("not tiff at all".toByteArray(Charsets.ISO_8859_1)),
        )
        for (original in files) {
            val target = ByteArrayTarget(original.copyOf())
            assertEquals(Status.CANNOT_PATCH, ExifInPlaceWriter.write(target, Container.JPEG, millis, tokyo, warsaw, requireExact = true).status)
            assertArrayEquals(original, target.data)
        }
    }

    @Test
    fun heifDateIsOverwrittenInPlace() {
        for (file in listOf(ExifSamples.heif(ExifSamples.tiff()), ExifSamples.heif(ExifSamples.tiff(littleEndian = false), ilocVersion = 0), ExifSamples.heif(ExifSamples.tiff(), inIdat = true))) {
            val target = ByteArrayTarget(file.copyOf())
            assertEquals(Status.WRITTEN, ExifInPlaceWriter.write(target, Container.HEIF, millis, tokyo, warsaw, requireExact = false).status)
            assertEquals(file.size, target.data.size)
            val tiff = block(target.data, Container.HEIF)
            assertEquals("2024:05:01 19:00:00", ExifSamples.textOf(tiff, Field.DATE_TIME_ORIGINAL))
            assertEquals("+09:00", ExifSamples.textOf(tiff, Field.OFFSET_TIME_ORIGINAL))
            assertTrue(file.indices.count { file[it] != target.data[it] } < 100)
        }
    }

    @Test
    fun heifWithoutAnOffsetFieldGetsTheLocalTimeAndSaysTheZoneIsMissing() {
        val file = ExifSamples.heif(ExifSamples.tiff(exif = dateOnly))
        val target = ByteArrayTarget(file.copyOf())
        assertEquals(Status.WRITTEN_WITHOUT_ZONE, ExifInPlaceWriter.write(target, Container.HEIF, millis, tokyo, warsaw, requireExact = false).status)
        val tiff = block(target.data, Container.HEIF)
        assertEquals("2024:05:01 19:00:00", ExifSamples.textOf(tiff, Field.DATE_TIME_ORIGINAL))
        assertNull(ExifSamples.textOf(tiff, Field.OFFSET_TIME_ORIGINAL))
    }

    @Test
    fun heifWithoutExifCannotBePatched() {
        val file = ExifSamples.heif(null)
        val target = ByteArrayTarget(file.copyOf())
        assertEquals(Status.CANNOT_PATCH, ExifInPlaceWriter.write(target, Container.HEIF, millis, tokyo, warsaw, requireExact = false).status)
        assertArrayEquals(file, target.data)
        assertNotNull(Mp4Atoms.parseFile(target, 0, target.size()).firstOrNull { it.type == "meta" })
    }

    @Test
    fun aWriteThatDoesNotReadBackFails() {
        // Storage that takes the bytes and keeps the old ones.
        val target = object : RandomAccessTarget by ByteArrayTarget(ExifSamples.jpeg(ExifSamples.tiff())) {
            override fun writeFully(position: Long, src: ByteBuffer) = Unit
        }
        try {
            ExifInPlaceWriter.write(target, Container.JPEG, millis, tokyo, warsaw, requireExact = false)
            fail("a write that left nothing in the file passed")
        } catch (e: IOException) {
            assertEquals("The date fields differ from the requested date after writing", e.message)
        }
    }
}
