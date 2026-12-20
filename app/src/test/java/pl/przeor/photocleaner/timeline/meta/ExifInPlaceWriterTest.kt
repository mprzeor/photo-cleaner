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

    // ---- a write that fails half-way ---------------------------------------------------------

    @Test
    fun aWriteThatFailsAfterTheFirstFieldLeavesNoHalfWrittenDate() {
        // The new time of day with the old zone would be a date nobody asked for.
        for ((container, original) in listOf(Container.JPEG to ExifSamples.jpeg(ExifSamples.tiff()), Container.HEIF to ExifSamples.heif(ExifSamples.tiff()))) {
            val fields = ExifInPlaceWriter.write(ByteArrayTarget(original.copyOf()), container, millis, tokyo, warsaw, requireExact = false).patches.size
            assertTrue("the sample has several date fields", fields > 1)
            for (failAt in 1..fields) {
                val target = FlakyTarget(original.copyOf()).apply { this.failAt = failAt }
                try {
                    ExifInPlaceWriter.write(target, container, millis, tokyo, warsaw, requireExact = false)
                    fail("expected the write to fail")
                } catch (e: IOException) {
                    assertEquals("storage went away", e.message)
                }
                assertArrayEquals("$container, failing at write $failAt", original, target.data)
            }
        }
    }

    @Test
    fun theWriteGoesThroughTheApplierItIsGiven() {
        // In the app that is the journal which settles a write cut short by the app being killed.
        val target = ByteArrayTarget(ExifSamples.jpeg(ExifSamples.tiff()))
        val through = ArrayList<List<BytePatch>>()

        val result = ExifInPlaceWriter.write(target, Container.JPEG, millis, tokyo, warsaw, requireExact = false) { file, patches, verify ->
            through += patches
            PatchApplier.Direct.run(file, patches, verify)
        }

        assertTrue(result.written)
        assertEquals(1, through.size)
        assertEquals(result.patches.map { it.offset }, through[0].map { it.offset })
    }

    @Test
    fun aWriteThatDoesNotReadBackFails() {
        // Storage that takes the bytes and keeps the old ones.
        val target = ByteArrayTarget(ExifSamples.jpeg(ExifSamples.tiff()))
        try {
            ExifInPlaceWriter.write(target, Container.JPEG, millis, tokyo, warsaw, requireExact = false) { _, _, verify -> verify() }
            fail("a write that left nothing in the file passed")
        } catch (e: IOException) {
            assertEquals("The date fields differ from the requested date after writing", e.message)
        }
    }

    // ---- undo -----------------------------------------------------------------------------

    @Test
    fun undoingTheReportedPatchesRestoresTheFileByteForByte() {
        val files = listOf(
            Container.JPEG to ExifSamples.jpeg(ExifSamples.tiff()),
            Container.JPEG to ExifSamples.jpeg(ExifSamples.tiff(littleEndian = false), xmpFirst = true),
            Container.HEIF to ExifSamples.heif(ExifSamples.tiff()),
            Container.HEIF to ExifSamples.heif(ExifSamples.tiff(), inIdat = true),
            Container.HEIF to ExifSamples.heif(ExifSamples.tiff(exif = dateOnly)),
        )
        for ((container, original) in files) {
            val target = ByteArrayTarget(original.copyOf())
            val result = ExifInPlaceWriter.write(target, container, millis, tokyo, warsaw, requireExact = false)
            assertTrue(result.written)
            assertFalse(original.contentEquals(target.data))
            // The patches describe exactly what the write did: old bytes from the original, new bytes now in the file.
            for (patch in result.patches) {
                val at = patch.offset.toInt()
                assertArrayEquals(patch.old, original.copyOfRange(at, at + patch.old.size))
                assertArrayEquals(patch.new, target.data.copyOfRange(at, at + patch.new.size))
            }
            BytePatch.revert(target, result.patches)
            assertArrayEquals(original, target.data)
        }
    }

    @Test
    fun aWriteThatLeavesTheFileAloneReportsNothingToUndo() {
        val notExact = ByteArrayTarget(ExifSamples.jpeg(ExifSamples.tiff(exif = dateOnly)))
        assertTrue(ExifInPlaceWriter.write(notExact, Container.JPEG, millis, tokyo, warsaw, requireExact = true).patches.isEmpty())
        val noExif = ByteArrayTarget(ExifSamples.heif(null))
        val result = ExifInPlaceWriter.write(noExif, Container.HEIF, millis, tokyo, warsaw, requireExact = false)
        assertFalse(result.written)
        assertTrue(result.patches.isEmpty())
    }

    @Test
    fun writingTheDateTheFileAlreadyHasChangesNothingAndCanBeUndone() {
        // For example the time in the confirmation dialog was moved and then moved back.
        val target = ByteArrayTarget(ExifSamples.jpeg(ExifSamples.tiff()))
        ExifInPlaceWriter.write(target, Container.JPEG, millis, tokyo, warsaw, requireExact = true)
        val before = target.data.copyOf()

        val again = ExifInPlaceWriter.write(target, Container.JPEG, millis, tokyo, warsaw, requireExact = true)

        assertEquals(Status.WRITTEN, again.status)
        assertTrue("a field that already holds the date is not written again", again.patches.isEmpty())
        assertArrayEquals(before, target.data)
        BytePatch.revert(target, again.patches) // was refused as "changed since", although nobody touched the file
        assertArrayEquals(before, target.data)
    }

    @Test
    fun onlyTheFieldsThatDifferAreWrittenAndUndone() {
        val target = ByteArrayTarget(ExifSamples.jpeg(ExifSamples.tiff()))
        val first = ExifInPlaceWriter.write(target, Container.JPEG, millis, tokyo, warsaw, requireExact = true)
        val before = target.data.copyOf()

        // The same time of day in another zone: the date fields stay, only the zone fields change.
        val sameClockInWarsaw = millis + 7 * 3_600_000L
        val second = ExifInPlaceWriter.write(target, Container.JPEG, sameClockInWarsaw, warsaw, warsaw, requireExact = true)

        assertEquals(Status.WRITTEN, second.status)
        assertTrue(second.patches.isNotEmpty())
        assertTrue("the date fields were written again", second.patches.size < first.patches.size)
        assertTrue(second.patches.none { it.changesNothing })
        BytePatch.revert(target, second.patches)
        assertArrayEquals(before, target.data)
    }

    @Test
    fun undoIsRefusedOnceTheDateWasChangedAgain() {
        val target = ByteArrayTarget(ExifSamples.jpeg(ExifSamples.tiff()))
        val first = ExifInPlaceWriter.write(target, Container.JPEG, millis, tokyo, warsaw, requireExact = true)
        ExifInPlaceWriter.write(target, Container.JPEG, millis + 3_600_000L, tokyo, warsaw, requireExact = true)
        val afterSecond = target.data.copyOf()
        try {
            BytePatch.revert(target, first.patches)
            throw AssertionError("The stale undo should have been refused")
        } catch (expected: FileChangedException) {
            assertArrayEquals(afterSecond, target.data)
        }
    }
}
