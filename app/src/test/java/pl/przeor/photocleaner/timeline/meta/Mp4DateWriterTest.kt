package pl.przeor.photocleaner.timeline.meta

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test
import pl.przeor.photocleaner.timeline.meta.Mp4DateWriter.NamedZone
import pl.przeor.photocleaner.timeline.meta.Mp4Samples.ByteArrayTarget
import pl.przeor.photocleaner.timeline.meta.Mp4Samples.OLD_TEXT_DATE
import java.io.IOException
import java.nio.ByteBuffer
import java.time.ZoneId
import java.time.ZoneOffset

class Mp4DateWriterTest {

    private fun strings(data: ByteArray, needle: String): Int {
        val text = String(data, Charsets.ISO_8859_1)
        var count = 0
        var idx = text.indexOf(needle)
        while (idx >= 0) {
            count++
            idx = text.indexOf(needle, idx + 1)
        }
        return count
    }

    @Test
    fun readsCreationTimeFromMvhd() {
        val epochMillis = 1_714_557_600_000L // 2024-05-01T10:00:00Z
        val target = ByteArrayTarget(Mp4Samples.file(Mp4DateWriter.toMp4Seconds(epochMillis)))
        assertEquals(epochMillis, Mp4DateWriter.readCreationTime(target))
    }

    @Test
    fun readsTextDateWithItsOffset() {
        val dates = Mp4DateWriter.readDates(ByteArrayTarget(Mp4Samples.file(0)))
        assertNotNull(dates)
        assertNull(dates!!.creationMillis)
        assertEquals(OLD_TEXT_DATE, dates.textDate)
        assertEquals(ZoneOffset.UTC, Parsers.parseOffsetDateTime(dates.textDate)!!.offset)
    }

    @Test
    fun writtenTextDateCarriesTheRequestedZone() {
        val target = ByteArrayTarget(Mp4Samples.file(0))
        Mp4DateWriter.writeCreationTime(target, 1_714_557_600_000L, ZoneOffset.ofHours(9))
        assertEquals("2024-05-01T19:00:00+0900", Mp4DateWriter.readDates(target)!!.textDate)
    }

    // ---- the textual date and the zone the file names ------------------------------------------

    private val may1st = 1_714_557_600_000L // 2024-05-01T10:00:00Z
    private val tokyo: ZoneId = ZoneOffset.ofHours(9)

    /** A file whose textual dates read [textDate], after the date was set to [may1st] in [zone]. */
    private fun written(textDate: String?, zone: ZoneId = tokyo, utcOffset: String? = null): ByteArrayTarget =
        ByteArrayTarget(Mp4Samples.file(Mp4DateWriter.toMp4Seconds(1_600_000_000_000L), textDate = textDate, utcOffset = utcOffset))
            .also { Mp4DateWriter.writeCreationTime(it, may1st, zone) }

    @Test
    fun aTextDateIsRewrittenInTheFormTheFileUses() {
        val forms = mapOf(
            "2020-01-01T00:00:00+0000" to "2024-05-01T19:00:00+0900",
            "2020-01-01T00:00:00+00:00" to "2024-05-01T19:00:00+09:00",         // ISO, with a colon
            "2020-01-01T02:00:00.123+0200" to "2024-05-01T19:00:00.000+0900",   // with a fraction of a second
            "2020-01-01T02:00:00.5+02:00" to "2024-05-01T19:00:00.0+09:00",
            "2020-01-01T02:00:00.123456-05:00" to "2024-05-01T19:00:00.000000+09:00",
            // A fraction of any length with a zone without a colon: written all along, but not read back.
            "2020-01-01T02:00:00.5+0200" to "2024-05-01T19:00:00.0+0900",
            "2020-01-01T02:00:00.123456+0200" to "2024-05-01T19:00:00.000000+0900",
            "2020-01-01T02:00:00.123456789-0500" to "2024-05-01T19:00:00.000000000+0900",
        )
        for ((before, after) in forms) {
            val target = written(before)
            val dates = Mp4DateWriter.readDates(target)!!

            assertEquals(before, after, dates.textDate)
            assertEquals(before, 2, strings(target.data, after)) // the QuickTime key and the iTunes one
            // What the reader makes of it: the moment that was asked for, in the zone that was asked for.
            assertEquals(before, may1st, Parsers.parseOffsetDateTime(dates.textDate)!!.toInstant().toEpochMilli())
            assertEquals(before, ZoneOffset.ofHours(9), dates.offset)
            assertEquals(before, NamedZone.WRITTEN, Mp4DateWriter.namedZone(target, may1st, tokyo))
        }
    }

    @Test
    fun aZoneWithDaylightSavingIsWrittenWithTheOffsetOfThatDay() {
        val target = written("2020-01-01T00:00:00+00:00", zone = ZoneId.of("Europe/Warsaw"))

        assertEquals("2024-05-01T12:00:00+02:00", Mp4DateWriter.readDates(target)!!.textDate)
        assertEquals(NamedZone.WRITTEN, Mp4DateWriter.namedZone(target, may1st, ZoneId.of("Europe/Warsaw")))
        // The offset that counts is the one of the day that was written, not the zone's other one.
        assertEquals(NamedZone.OTHER, Mp4DateWriter.namedZone(target, may1st, ZoneOffset.ofHours(1)))
    }

    @Test
    fun aTextDateInUtcStaysInUtcAndTheZoneIsReportedAsNotStored() {
        // "…Z" has no room for "+09:00". The moment is right; the zone the file names is still UTC.
        for ((before, after) in mapOf("2020-01-01T00:00:00Z" to "2024-05-01T10:00:00Z", "2020-01-01T00:00:00.000Z" to "2024-05-01T10:00:00.000Z")) {
            val target = written(before)
            val dates = Mp4DateWriter.readDates(target)!!

            assertEquals(after, dates.textDate)
            assertEquals(may1st, dates.creationMillis)
            assertEquals(ZoneOffset.UTC, dates.offset)
            assertEquals(NamedZone.OTHER, Mp4DateWriter.namedZone(target, may1st, tokyo))
            // Asked for UTC, nothing is left unsaid.
            assertEquals(NamedZone.WRITTEN, Mp4DateWriter.namedZone(written(before, zone = ZoneOffset.UTC), may1st, ZoneOffset.UTC))
        }
    }

    @Test
    fun aTextDateInAFormTheWriterDoesNotKnowIsLeftAloneAndTheZoneIsReportedAsNotStored() {
        // Without seconds: the reader takes it (ISO), the writer has no form of that length for it.
        val before = "2020-01-01T02:00+02:00"
        val target = written(before)
        val dates = Mp4DateWriter.readDates(target)!!

        assertEquals(before, dates.textDate)
        assertEquals(may1st, dates.creationMillis)       // the moment is in the header all the same
        assertEquals(ZoneOffset.ofHours(2), dates.offset) // but the file still names its old zone
        assertEquals(NamedZone.OTHER, Mp4DateWriter.namedZone(target, may1st, tokyo))
    }

    @Test
    fun aTextThatIsNotADateIsNeverOverwritten() {
        // As long as the date the writer used to put there, but not a date.
        val note = "Holiday in Tokyo, part 2"
        assertEquals(24, note.length)

        val target = written(note)

        assertEquals(note, Mp4DateWriter.readDates(target)!!.textDate)
        assertEquals(2, strings(target.data, note))
        assertEquals("a file that names no zone has nothing that disagrees", NamedZone.NONE, Mp4DateWriter.namedZone(target, may1st, tokyo))
    }

    @Test
    fun aFileWithoutAnyTextDateNamesNoZoneOrTheOneOfSamsungsKey() {
        val plain = written(textDate = null)
        assertNull(Mp4DateWriter.readDates(plain)!!.textDate)
        assertNull(Mp4DateWriter.readDates(plain)!!.offset)
        // Nothing is left unsaved in such a file, and the zone is not in it either: it must not
        // be shown as if the file named it.
        assertEquals(NamedZone.NONE, Mp4DateWriter.namedZone(plain, may1st, tokyo))

        val galaxy = written(textDate = null, utcOffset = "+0100")
        assertEquals(ZoneOffset.ofHours(9), Mp4DateWriter.readDates(galaxy)!!.offset)
        assertEquals(NamedZone.WRITTEN, Mp4DateWriter.namedZone(galaxy, may1st, tokyo))

        // Samsung's key in a form the writer leaves alone, but one the reader takes: the old zone stays.
        val zulu = written(textDate = null, utcOffset = "Z")
        assertEquals(ZoneOffset.UTC, Mp4DateWriter.readDates(zulu)!!.offset)
        assertEquals(NamedZone.OTHER, Mp4DateWriter.namedZone(zulu, may1st, tokyo))
    }

    @Test
    fun askingAboutTheZoneOfAFileThatCannotBeReadIsNotAFailure() {
        assertEquals(NamedZone.NONE, Mp4DateWriter.namedZone(ByteArrayTarget(ByteArray(3)), may1st, tokyo))

        // The storage went away right after the write: the file is taken to name no zone, so
        // that none is shown as read from it and nothing is reported as left unsaved.
        val data = written("2020-01-01T02:00:00+02:00").data
        val unreadable = object : RandomAccessTarget {
            override fun size(): Long = data.size.toLong()
            override fun readFully(position: Long, dst: ByteBuffer) = throw IOException("storage went away")
            override fun writeFully(position: Long, src: ByteBuffer) = throw IOException("storage went away")
            override fun close() {}
        }
        assertEquals(NamedZone.NONE, Mp4DateWriter.namedZone(unreadable, may1st, tokyo))
    }

    // ---- a write that does not read back -----------------------------------------------------

    @Test
    fun aVideoWriteThatDoesNotReadBackFails() {
        // Storage that takes the bytes and keeps the old ones.
        val original = Mp4Samples.file(Mp4DateWriter.toMp4Seconds(1_600_000_000_000L))
        val target = object : RandomAccessTarget by ByteArrayTarget(original) {
            override fun writeFully(position: Long, src: ByteBuffer) = Unit
        }
        try {
            Mp4DateWriter.writeCreationTime(target, may1st, tokyo)
            fail("a write that left nothing in the file passed")
        } catch (e: IOException) {
            assertEquals("The video headers differ from the requested date after writing", e.message)
        }
    }

    @Test
    fun zeroCreationTimeMeansNoDate() {
        assertNull(Mp4DateWriter.readCreationTime(ByteArrayTarget(Mp4Samples.file(0))))
    }

    @Test
    fun writesAllHeadersAndSameLengthTextDates() {
        val original = Mp4Samples.file(0)
        val target = ByteArrayTarget(original.copyOf())
        val epochMillis = 1_714_557_600_000L
        Mp4DateWriter.writeCreationTime(target, epochMillis, ZoneOffset.UTC)

        assertEquals(original.size, target.data.size)
        assertEquals(epochMillis, Mp4DateWriter.readCreationTime(target))
        val expectedText = Parsers.formatAppleDate(epochMillis, ZoneOffset.UTC)
        assertEquals("2024-05-01T10:00:00+0000", expectedText)
        assertEquals(2, strings(target.data, expectedText))
        assertEquals(0, strings(target.data, OLD_TEXT_DATE))
        assertEquals(1, strings(target.data, "short"))

        val moovStart = original.indexOfMoov()
        val moov = target.data.copyOfRange(moovStart, moovStart + ByteBuffer.wrap(original).getInt(moovStart))
        val patched = Mp4DateWriter.patchTimes(moov, epochMillis, ZoneOffset.UTC)
        assertEquals(1, patched.mvhd)
        assertEquals(2, patched.trackHeaders)
        assertEquals(2, patched.textDates)
    }

    @Test
    fun theWrittenTimeIsInEveryHeaderOfTheFile() {
        val epochMillis = 1_714_557_600_000L
        val old = Mp4DateWriter.toMp4Seconds(1_600_000_000_000L)
        val new = Mp4DateWriter.toMp4Seconds(epochMillis)
        val target = ByteArrayTarget(Mp4Samples.file(old))
        assertEquals(listOf("mvhd" to (old to old), "tkhd" to (old to old), "mdhd" to (old to old)), headerTimes(target.data))

        Mp4DateWriter.writeCreationTime(target, epochMillis, ZoneOffset.UTC)

        // Creation and modification time of the movie, the track and the media header (the last one in its 64-bit form).
        assertEquals(listOf("mvhd" to (new to new), "tkhd" to (new to new), "mdhd" to (new to new)), headerTimes(target.data))
    }

    @Test
    fun readsSamsungUtcOffset() {
        val dates = Mp4DateWriter.readDates(ByteArrayTarget(Mp4Samples.file(0, utcOffset = "+0100")))!!
        assertEquals("+0100", dates.utcOffset)
        assertEquals(ZoneOffset.ofHours(1), Parsers.parseVideoOffset(dates.utcOffset))
        assertNull(Mp4DateWriter.readDates(ByteArrayTarget(Mp4Samples.file(0)))!!.utcOffset)
    }

    @Test
    fun rewritesSamsungUtcOffsetInTheFilesOwnFormat() {
        val epochMillis = 1_714_557_600_000L // 2024-05-01T10:00:00Z, summer time in Warsaw

        val compact = ByteArrayTarget(Mp4Samples.file(0, utcOffset = "+0100"))
        Mp4DateWriter.writeCreationTime(compact, epochMillis, ZoneId.of("Europe/Warsaw"))
        assertEquals("+0200", Mp4DateWriter.readDates(compact)!!.utcOffset)
        assertEquals(epochMillis, Mp4DateWriter.readCreationTime(compact))

        val colon = ByteArrayTarget(Mp4Samples.file(0, utcOffset = "-05:00"))
        Mp4DateWriter.writeCreationTime(colon, epochMillis, ZoneOffset.ofHoursMinutes(5, 30))
        assertEquals("+05:30", Mp4DateWriter.readDates(colon)!!.utcOffset)

        val odd = ByteArrayTarget(Mp4Samples.file(0, utcOffset = "GMT+1"))
        Mp4DateWriter.writeCreationTime(odd, epochMillis, ZoneOffset.ofHours(4))
        assertEquals("GMT+1", Mp4DateWriter.readDates(odd)!!.utcOffset) // unknown form: left alone
        assertNull(Parsers.parseVideoOffset("GMT+1"))

        val moovStart = compact.data.indexOfMoov()
        val moov = compact.data.copyOfRange(moovStart, moovStart + ByteBuffer.wrap(compact.data).getInt(moovStart))
        assertEquals(1, Mp4DateWriter.patchTimes(moov, epochMillis, ZoneOffset.UTC).utcOffsets)
    }

    @Test(expected = IOException::class)
    fun rejectsNonMp4Content() {
        Mp4DateWriter.writeCreationTime(ByteArrayTarget(ByteArray(64)), 1_714_557_600_000L, ZoneOffset.UTC)
    }

    private fun ByteArray.indexOfMoov(): Int = String(this, Charsets.ISO_8859_1).indexOf("moov") - 4

    /** Creation and modification time (MP4 seconds) of the movie, track and media headers, in file order. */
    private fun headerTimes(data: ByteArray): List<Pair<String, Pair<Long, Long>>> {
        val moov = Mp4Atoms.readMoov(ByteArrayTarget(data))!!
        val headers = ArrayList<Mp4Atoms.Atom>()
        for (child in Mp4Atoms.children(moov, Mp4Atoms.moovAtom(moov))) {
            when (child.type) {
                "mvhd" -> headers += child
                "trak" -> for (t in Mp4Atoms.children(moov, child)) {
                    when (t.type) {
                        "tkhd" -> headers += t
                        "mdia" -> headers += Mp4Atoms.children(moov, t).filter { it.type == "mdhd" }
                    }
                }
            }
        }
        val bytes = ByteBuffer.wrap(moov)
        return headers.map { header ->
            val body = header.bodyOffset.toInt()
            val times = when (moov[body].toInt()) {
                0 -> (bytes.getInt(body + 4).toLong() and 0xFFFFFFFFL) to (bytes.getInt(body + 8).toLong() and 0xFFFFFFFFL)
                else -> bytes.getLong(body + 4) to bytes.getLong(body + 12)
            }
            header.type to times
        }
    }
}
