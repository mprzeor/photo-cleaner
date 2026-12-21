package pl.przeor.photocleaner.timeline.meta

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.przeor.photocleaner.timeline.meta.ExifDateFields.Field
import pl.przeor.photocleaner.timeline.meta.ExifSamples.Entry
import pl.przeor.photocleaner.timeline.meta.ExifSamples.OLD_DATE
import pl.przeor.photocleaner.timeline.meta.ExifSamples.OLD_OFFSET
import java.io.IOException
import java.time.ZoneId
import java.time.ZoneOffset

class ExifDateFieldsTest {
    private val millis = 1_714_557_600_000L // 2024-05-01T10:00:00Z
    private val tokyo: ZoneId = ZoneOffset.ofHours(9)
    private val warsaw: ZoneId = ZoneId.of("Europe/Warsaw")

    private fun applied(tiff: ByteArray, plan: ExifDateFields.Plan): ByteArray {
        val out = tiff.copyOf()
        for (patch in plan.patches) System.arraycopy(patch.bytes, 0, out, patch.position, patch.bytes.size)
        return out
    }

    @Test
    fun locatesFieldsInBothByteOrders() {
        for (littleEndian in listOf(true, false)) {
            val tiff = ExifSamples.tiff(littleEndian)
            val located = ExifDateFields.locate(tiff)
            assertEquals(Field.entries.toSet(), located.map { it.field }.toSet())
            assertEquals(OLD_DATE, ExifSamples.textOf(tiff, Field.DATE_TIME_ORIGINAL))
            assertEquals(OLD_DATE, ExifSamples.textOf(tiff, Field.DATE_TIME))
            assertEquals(OLD_OFFSET, ExifSamples.textOf(tiff, Field.OFFSET_TIME_ORIGINAL))
            assertEquals("12", ExifSamples.textOf(tiff, Field.SUBSEC_TIME)) // stored inside its entry
            assertEquals(20, located.first { it.field == Field.DATE_TIME_ORIGINAL }.count)
        }
    }

    @Test
    fun planOverwritesEveryDateFieldAndKeepsLengths() {
        for (littleEndian in listOf(true, false)) {
            val tiff = ExifSamples.tiff(littleEndian)
            val plan = ExifDateFields.plan(tiff, ExifDateFields.locate(tiff), millis, tokyo, warsaw)!!
            assertTrue(plan.zoneStored)
            assertTrue(plan.exact)
            val out = applied(tiff, plan)
            assertEquals(tiff.size, out.size)
            for (field in listOf(Field.DATE_TIME_ORIGINAL, Field.DATE_TIME_DIGITIZED, Field.DATE_TIME)) {
                assertEquals("2024:05:01 19:00:00", ExifSamples.textOf(out, field))
            }
            for (field in listOf(Field.OFFSET_TIME_ORIGINAL, Field.OFFSET_TIME_DIGITIZED, Field.OFFSET_TIME)) {
                assertEquals("+09:00", ExifSamples.textOf(out, field))
            }
            assertEquals("00", ExifSamples.textOf(out, Field.SUBSEC_TIME))
            assertEquals("000", ExifSamples.textOf(out, Field.SUBSEC_TIME_ORIGINAL))
            assertEquals("000000", ExifSamples.textOf(out, Field.SUBSEC_TIME_DIGITIZED))
            // What is written is what the reader parses back.
            assertEquals(millis, Parsers.parseExifDate(ExifSamples.textOf(out, Field.DATE_TIME_ORIGINAL), ExifSamples.textOf(out, Field.OFFSET_TIME_ORIGINAL), warsaw))
            // Nothing but the date fields changed: the maker string next to them is intact.
            val changed = tiff.indices.count { tiff[it] != out[it] }
            assertTrue("changed $changed bytes", changed in 1..90)
            assertTrue(String(out, Charsets.ISO_8859_1).contains("samsung"))
        }
    }

    @Test
    fun withoutAnOffsetFieldThePlanIsExactOnlyInTheDeviceZone() {
        val tiff = ExifSamples.tiff(exif = listOf(Entry(0x9003, OLD_DATE)))
        val located = ExifDateFields.locate(tiff)

        val sameZone = ExifDateFields.plan(tiff, located, millis, warsaw, warsaw)!!
        assertFalse(sameZone.zoneStored)
        assertTrue(sameZone.exact)
        assertEquals("2024:05:01 12:00:00", ExifSamples.textOf(applied(tiff, sameZone), Field.DATE_TIME_ORIGINAL))

        val otherZone = ExifDateFields.plan(tiff, located, millis, tokyo, warsaw)!!
        assertFalse(otherZone.zoneStored)
        assertFalse(otherZone.exact)
        assertEquals("2024:05:01 19:00:00", ExifSamples.textOf(applied(tiff, otherZone), Field.DATE_TIME_ORIGINAL))
    }

    @Test
    fun theOffsetThatCountsBelongsToTheDateTheReaderUses() {
        // DateTimeOriginal is absent, so the reader falls back to DateTimeDigitized and its offset.
        val withOffset = ExifSamples.tiff(exif = listOf(Entry(0x9004, OLD_DATE), Entry(0x9012, OLD_OFFSET)))
        assertTrue(ExifDateFields.plan(withOffset, ExifDateFields.locate(withOffset), millis, tokyo, warsaw)!!.zoneStored)
        val wrongOffset = ExifSamples.tiff(exif = listOf(Entry(0x9004, OLD_DATE), Entry(0x9011, OLD_OFFSET)))
        assertFalse(ExifDateFields.plan(wrongOffset, ExifDateFields.locate(wrongOffset), millis, tokyo, warsaw)!!.zoneStored)
    }

    @Test
    fun valuesWithoutATerminatingNulAreOverwrittenToo() {
        val tiff = ExifSamples.tiff(exif = listOf(Entry(0x9003, OLD_DATE, count = 19), Entry(0x9011, OLD_OFFSET, count = 6)))
        val out = applied(tiff, ExifDateFields.plan(tiff, ExifDateFields.locate(tiff), millis, tokyo, warsaw)!!)
        assertEquals("2024:05:01 19:00:00", ExifSamples.textOf(out, Field.DATE_TIME_ORIGINAL))
        assertEquals("+09:00", ExifSamples.textOf(out, Field.OFFSET_TIME_ORIGINAL))
    }

    @Test
    fun noPlanWithoutADateFieldOrWithAFieldThatCannotTakeTheValue() {
        val undated = ExifSamples.tiff(ifd0 = listOf(Entry(0x010F, "samsung")), exif = listOf(Entry(0x9011, OLD_OFFSET)))
        assertNull(ExifDateFields.plan(undated, ExifDateFields.locate(undated), millis, tokyo, warsaw))

        val noExifIfd = ExifSamples.tiff(ifd0 = listOf(Entry(0x010F, "samsung")), exif = null)
        assertTrue(ExifDateFields.locate(noExifIfd).isEmpty())

        val shortDate = ExifSamples.tiff(exif = listOf(Entry(0x9003, OLD_DATE), Entry(0x9004, "2020:01:02", count = 11)))
        assertNull(ExifDateFields.plan(shortDate, ExifDateFields.locate(shortDate), millis, tokyo, warsaw))

        val binaryDate = ExifSamples.tiff(exif = listOf(Entry(0x9003, OLD_DATE, type = 7)))
        assertFalse(ExifDateFields.locate(binaryDate).single { it.field == Field.DATE_TIME_ORIGINAL }.ascii)
        assertNull(ExifDateFields.plan(binaryDate, ExifDateFields.locate(binaryDate), millis, tokyo, warsaw))
    }

    @Test
    fun onlyIfd0DateIsEnough() {
        val tiff = ExifSamples.tiff(exif = null)
        val plan = ExifDateFields.plan(tiff, ExifDateFields.locate(tiff), millis, warsaw, warsaw)
        assertNotNull(plan)
        assertEquals(1, plan!!.patches.size)
        assertArrayEquals("2024:05:01 12:00:00\u0000".toByteArray(Charsets.US_ASCII), plan.patches[0].bytes)
    }

    @Test(expected = IOException::class)
    fun rejectsABlockThatIsNotTiff() {
        ExifDateFields.locate("JFIF\u0000\u0000\u0000\u0000\u0000\u0000".toByteArray(Charsets.ISO_8859_1))
    }

    @Test(expected = IOException::class)
    fun rejectsADirectoryPointingOutsideTheBlock() {
        val tiff = ExifSamples.tiff()
        ExifDateFields.locate(tiff.copyOf(tiff.size - 30)) // cuts off the long values
    }
}
