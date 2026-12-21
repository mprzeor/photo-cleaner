package pl.przeor.photocleaner.timeline.meta

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import pl.przeor.photocleaner.timeline.io.ReplaceJournal.Recovered
import pl.przeor.photocleaner.timeline.io.ReplaceJournal.Recovered.State
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.zip.CRC32
import java.util.zip.CheckedOutputStream

class PatchJournalTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val dir: File by lazy { File(temp.root, "pending-patches") }
    private val uri = "content://docs/photo.jpg"
    private val name = "photo.jpg"

    private val original = ByteArray(200) { (it * 7 + 3).toByte() }

    /** Three ranges, as a date change has them: the date, its zone, the fraction of a second. Every byte changes. */
    private val patches = listOf(patch(10, 19), patch(60, 6), patch(150, 3))
    private val written = original.copyOf().also { file -> patches.forEach { it.new.copyInto(file, it.offset.toInt()) } }

    private fun patch(offset: Int, length: Int): BytePatch {
        val old = original.copyOfRange(offset, offset + length)
        return BytePatch(offset.toLong(), old, ByteArray(length) { (old[it].toInt() xor 0xFF).toByte() })
    }

    /** [gone] are the documents known to exist no more. */
    private fun journal(gone: Set<String> = emptySet()) = PatchJournal(dir) { it in gone }

    /** Makes [record] fail to read, as a storage error does, without damaging it; returns what makes it readable again. */
    private fun unreadable(record: File): () -> Unit {
        val bytes = record.readBytes()
        assertTrue(record.delete() && record.mkdir())
        return {
            assertTrue(record.delete())
            record.writeBytes(bytes)
        }
    }

    private fun records(): List<String> = dir.listFiles().orEmpty().map { it.name }

    private fun file() = FlakyTarget(original.copyOf())

    /** A write to [file] that ends the process where [file] says; the record it leaves is what the next start finds. */
    private fun killedWhileWriting(file: FlakyTarget, target: String = uri, verify: () -> Unit = {}) {
        try {
            journal().apply(file, target, name, patches, verify)
            fail("the write was meant to be cut short")
        } catch (_: Killed) {
        }
        assertEquals(1, records().count { it.endsWith(".patch") }.coerceAtMost(1))
    }

    private fun recover(file: FlakyTarget): List<Recovered> = journal().recover { file }

    // One photo, addressed through two folders the user picked: DCIM, and DCIM/Camera inside it.
    private val storage = "content://com.android.externalstorage.documents"
    private val throughDcim = "$storage/tree/primary%3ADCIM/document/primary%3ADCIM%2FCamera%2FIMG_1.jpg"
    private val throughCamera = "$storage/tree/primary%3ADCIM%2FCamera/document/primary%3ADCIM%2FCamera%2FIMG_1.jpg"

    // ---- a write that is not cut short -----------------------------------------------------------

    @Test
    fun aWriteThatGoesThroughLeavesTheNewBytesAndNoRecord() {
        val file = file()
        var verified = false

        journal().apply(file, uri, name, patches) { verified = true }

        assertArrayEquals(written, file.data)
        assertTrue(verified)
        assertTrue(records().isEmpty())
    }

    @Test
    fun theRecordIsOnDiskBeforeTheFirstByteIsWritten() {
        val file = file()
        val seen = ArrayList<List<String>>()
        file.beforeWrite = { seen += records() }

        journal().apply(file, uri, name, patches) {}

        assertEquals(3, seen.size)
        for (atThatMoment in seen) {
            assertEquals(1, atThatMoment.size)
            assertTrue(atThatMoment.single().endsWith(".patch")) // complete, under its final name
        }
    }

    @Test
    fun writingNothingNeedsNoRecord() {
        var verified = false

        journal().apply(file(), uri, name, emptyList()) { verified = true }

        assertTrue(verified)
        assertFalse(dir.exists())
    }

    // ---- a write that fails while the app keeps running ----------------------------------------------

    @Test
    fun aWriteThatFailsHalfWayIsTakenBackAtOnce() {
        val file = file().apply { failAt = 2 }

        try {
            journal().apply(file, uri, name, patches) {}
            fail("expected the write to fail")
        } catch (e: IOException) {
            assertEquals("storage went away", e.message)
        }

        assertArrayEquals("no half-written date is left", original, file.data)
        assertTrue(records().isEmpty())
    }

    @Test
    fun aWriteThatDoesNotReadBackIsTakenBack() {
        val file = file()
        val mismatch = IOException("The date fields differ from the requested date after writing")

        try {
            journal().apply(file, uri, name, patches) { throw mismatch }
            fail("expected the write to fail")
        } catch (e: IOException) {
            assertSame(mismatch, e)
        }

        assertArrayEquals(original, file.data)
        assertTrue(records().isEmpty())
    }

    @Test
    fun whenTheFileCannotBePutBackTheRecordStaysAndTheNextStartDoesIt() {
        val file = file().apply { failFrom = 2 } // the first range goes in, then the storage is gone

        try {
            journal().apply(file, uri, name, patches) {}
            fail("expected the write to fail")
        } catch (e: IOException) {
            assertTrue(e.message, e.message!!.contains("could not be put back yet"))
        }
        assertFalse(original.contentEquals(file.data))
        assertFalse(written.contentEquals(file.data))
        assertEquals(1, records().size)

        file.failFrom = Int.MAX_VALUE // the storage is back
        assertEquals(listOf(Recovered(name, State.REVERTED)), recover(file))
        assertArrayEquals(original, file.data)
        assertTrue(records().isEmpty())
    }

    // ---- the app is killed during the write ----------------------------------------------------------

    @Test
    fun killedBetweenTwoRangesTheFileIsPutBackOnTheNextStart() {
        for (killAt in 2..3) {
            val file = file().apply { this.killAt = killAt }
            killedWhileWriting(file)
            assertFalse(original.contentEquals(file.data)) // the new date with the old zone, say

            assertEquals(listOf(Recovered(name, State.REVERTED)), recover(file))

            assertArrayEquals(original, file.data)
            assertTrue(records().isEmpty())
        }
    }

    @Test
    fun killedInsideARangeTheFileIsPutBackToo() {
        val file = file().apply { killAt = 1; tornAfter = 7 }
        killedWhileWriting(file)
        assertFalse(original.contentEquals(file.data))

        assertEquals(listOf(Recovered(name, State.REVERTED)), recover(file))

        assertArrayEquals(original, file.data)
    }

    @Test
    fun killedBeforeTheFirstByteThereIsNothingToDoAndNothingToSay() {
        val file = file().apply { killAt = 1 }
        killedWhileWriting(file)
        assertEquals(1, records().size)

        assertEquals(emptyList<Recovered>(), recover(file))

        assertArrayEquals(original, file.data)
        assertEquals(1, file.writes) // only the one that was cut short
        assertTrue(records().isEmpty())
    }

    @Test
    fun killedAfterTheLastByteTheWriteStays() {
        // Everything is in the file; only the record was still there. The date the user asked for is not taken away.
        val file = file()
        killedWhileWriting(file, verify = { throw Killed() })
        assertEquals(1, records().size)

        assertEquals(emptyList<Recovered>(), recover(file))

        assertArrayEquals(written, file.data)
        assertEquals(3, file.writes)
        assertTrue(records().isEmpty())
    }

    @Test
    fun aFileChangedBySomeoneElseSinceIsLeftAlone() {
        val file = file().apply { killAt = 2 }
        killedWhileWriting(file)
        // Another app rewrote the file: what sits at the recorded place is neither the old nor the new bytes.
        file.data[12] = (original[12].toInt() xor 0x55).toByte()
        val found = file.data.copyOf()

        assertEquals(listOf(Recovered(name, State.CHANGED)), recover(file))

        assertArrayEquals(found, file.data)
        assertEquals(2, file.writes)
        assertTrue(records().isEmpty())
    }

    @Test
    fun aFileThatGotShorterIsLeftAlone() {
        val file = file().apply { killAt = 2 }
        killedWhileWriting(file)
        file.data = file.data.copyOf(100) // the last range now lies beyond the end

        assertEquals(listOf(Recovered(name, State.CHANGED)), recover(file))

        assertEquals(100, file.data.size)
        assertEquals(2, file.writes)
    }

    @Test
    fun anotherFileThatLooksHalfWrittenInTheSamePlacesIsLeftAlone() {
        val file = file().apply { killAt = 2 }
        killedWhileWriting(file)
        // Another photo from the same camera took the place of this one. Its date sits in the same
        // bytes and happens to hold just what the cut-short write left there; the rest is its own.
        val other = ByteArray(200) { (it * 11 + 5).toByte() }
        for (patch in patches) file.data.copyInto(other, patch.offset.toInt(), patch.offset.toInt(), patch.offset.toInt() + patch.new.size)
        file.data = other.copyOf()

        assertEquals(listOf(Recovered(name, State.CHANGED)), recover(file))

        assertArrayEquals("nothing of the first photo was put into this one", other, file.data)
        assertEquals(2, file.writes)
        assertTrue(records().isEmpty())
    }

    @Test
    fun oneByteOutsideTheRangesIsEnoughToTellAnotherFile() {
        // The first and the last byte of the file, and the ones right next to a range.
        for (position in listOf(0, 9, 29, 59, 66, 149, 153, 199)) {
            dir.deleteRecursively()
            val file = file().apply { killAt = 2 }
            killedWhileWriting(file)
            file.data[position] = (file.data[position].toInt() xor 0x55).toByte()
            val found = file.data.copyOf()

            assertEquals("byte $position", listOf(Recovered(name, State.CHANGED)), recover(file))

            assertArrayEquals(found, file.data)
        }
    }

    @Test
    fun aFileThatGrewIsLeftAloneThoughItsRangesStillFit() {
        val file = file().apply { killAt = 2 }
        killedWhileWriting(file)
        file.data += ByteArray(10)
        val found = file.data.copyOf()

        assertEquals(listOf(Recovered(name, State.CHANGED)), recover(file))

        assertArrayEquals(found, file.data)
        assertEquals(2, file.writes)
    }

    @Test
    fun aFileEditedAfterAWriteThatWentThroughIsNothingToTalkAbout() {
        // The write was complete, only its record was still there. Whatever happened to the rest
        // of the file since, there is nothing to put back and nothing to tell the user.
        val file = file()
        killedWhileWriting(file, verify = { throw Killed() })
        file.data += ByteArray(10)

        assertEquals(emptyList<Recovered>(), recover(file))

        assertTrue(records().isEmpty())
    }

    @Test
    fun aRecordOfAnEarlierVersionIsSettledByItsRangesAlone() {
        val bytes = ByteArrayOutputStream()
        val checked = CheckedOutputStream(bytes, CRC32())
        DataOutputStream(checked).apply {
            writeInt(0x50544A50)
            writeInt(1) // the format without the size and the sample
            for (text in listOf(uri, name)) {
                writeInt(text.toByteArray().size)
                write(text.toByteArray())
            }
            writeInt(patches.size)
            for (patch in patches) {
                writeLong(patch.offset)
                writeInt(patch.old.size)
                write(patch.old)
                write(patch.new)
            }
            flush()
        }
        DataOutputStream(bytes).apply { writeLong(checked.checksum.value) }.flush()
        dir.mkdirs()
        File(dir, "0000000000001-abcdefgh.patch").writeBytes(bytes.toByteArray())
        val file = file()
        patches.first().new.copyInto(file.data, patches.first().offset.toInt()) // the first range went in, the others did not

        assertEquals(listOf(Recovered(name, State.REVERTED)), recover(file))

        assertArrayEquals(original, file.data)
        assertTrue(records().isEmpty())
    }

    @Test
    fun whileTheFolderOfRecordsCannotBeListedNothingIsWritten() {
        val file = file().apply { killAt = 2 }
        killedWhileWriting(file)
        val found = file.data.copyOf()
        assumeTrue(dir.setReadable(false))
        try {
            assumeTrue(dir.listFiles() == null)

            assertEquals(emptyList<Recovered>(), recover(file))
            try {
                journal().finish(uri) { file }
                fail("there may be an unfinished change of this file in the folder")
            } catch (e: IOException) {
                assertTrue(e.message, e.message!!.startsWith("The unfinished changes cannot be looked up right now (The folder of unfinished changes cannot be read)"))
            }
            assertArrayEquals(found, file.data)
            assertEquals(2, file.writes)
        } finally {
            dir.setReadable(true)
        }

        // The folder reads again, and the record in it is still there to put the file right.
        assertEquals(listOf(Recovered(name, State.REVERTED)), recover(file))
        assertArrayEquals(original, file.data)
    }

    @Test
    fun aChangeThatWasSettledButWhoseRecordWillNotGoAwayStillStandsInTheWay() {
        // While the record is there the next start settles it once more. A later date made of
        // digits of its old and its new one would look half-written to it, and be put back.
        val file = file().apply { killAt = 2 }
        killedWhileWriting(file)
        assumeTrue(dir.setWritable(false))
        try {
            try {
                journal().finish(uri) { file }
                assumeTrue(records().isNotEmpty()) // not when the tests run as root
                fail("the record is still there")
            } catch (e: IOException) {
                assertEquals("An earlier change of this file was settled, but its record cannot be removed, so nothing new was written to it", e.message)
            }
            assertArrayEquals("settled all the same", original, file.data)
        } finally {
            dir.setWritable(true)
        }

        journal().finish(uri) { file }
        assertTrue(records().isEmpty())
        assertArrayEquals(original, file.data)
    }

    @Test
    fun theRecordOfAWriteThatWentThroughStandsInTheWayJustTheSameWhileItCannotBeRemoved() {
        val file = file()
        killedWhileWriting(file, verify = { throw Killed() })
        assertArrayEquals(written, file.data)
        assumeTrue(dir.setWritable(false))
        try {
            try {
                journal().finish(uri) { file }
                assumeTrue(records().isNotEmpty()) // not when the tests run as root
                fail("the record is still there")
            } catch (e: IOException) {
                assertTrue(e.message, e.message!!.endsWith("its record cannot be removed, so nothing new was written to it"))
            }
        } finally {
            dir.setWritable(true)
        }
        assertArrayEquals("nothing was taken back", written, file.data)
    }

    @Test
    fun aRecordThatWentAwayByItselfStandsInNobodysWay() {
        // Removed between the look into the folder and the end of the settling: it is gone, which is all that was wanted.
        val file = file().apply { killAt = 2 }
        killedWhileWriting(file)

        journal().finish(uri) {
            dir.listFiles()!!.forEach { it.delete() }
            file
        }

        assertArrayEquals(original, file.data)
    }

    @Test
    fun withoutAFolderThereIsNothingUnfinished() {
        assertFalse(dir.exists())

        assertEquals(emptyList<Recovered>(), journal().recover { throw AssertionError("no file has a record") })
        journal().finish(uri) { throw AssertionError("this file has no record") }

        assertFalse(dir.exists())
    }

    @Test
    fun aFileThatIsGoneTakesItsRecordWithIt() {
        killedWhileWriting(file().apply { killAt = 2 })

        assertEquals(emptyList<Recovered>(), journal(gone = setOf(uri)).recover { throw FileNotFoundException("no such document") })

        assertTrue(records().isEmpty())
    }

    @Test
    fun aFileThatDoesNotOpenIsNotTakenForGone() {
        // With the SD card out the provider says "no such document" too. The file is still
        // half-written when the card is back, and the record is all that can put it right.
        val file = file().apply { killAt = 2 }
        killedWhileWriting(file)

        val cardOut = journal().recover { throw FileNotFoundException("no such document") }
        assertEquals(listOf(Recovered(name, State.PENDING, "no such document")), cardOut)
        assertEquals(1, records().size)

        assertEquals(listOf(Recovered(name, State.REVERTED)), recover(file))
        assertArrayEquals(original, file.data)
        assertTrue(records().isEmpty())
    }

    @Test
    fun aRecordThatDoesNotReadTodayIsKeptForTheNextStart() {
        val file = file().apply { killAt = 2 }
        killedWhileWriting(file)
        val found = file.data.copyOf()
        val readableAgain = unreadable(dir.listFiles()!!.single())

        val today = recover(file)
        assertEquals(listOf(Recovered("a file whose record cannot be read", State.PENDING, "its record cannot be read right now")), today)
        assertArrayEquals(found, file.data)
        assertEquals(1, records().size)

        readableAgain()
        assertEquals(listOf(Recovered(name, State.REVERTED)), recover(file))
        assertArrayEquals(original, file.data)
        assertTrue(records().isEmpty())
    }

    @Test
    fun nothingIsWrittenToAnyFileWhileARecordDoesNotRead() {
        // Nobody can tell which file that record is about, so it may be this one.
        val file = file().apply { killAt = 2 }
        killedWhileWriting(file)
        val readableAgain = unreadable(dir.listFiles()!!.single())

        for (target in listOf(uri, "content://docs/other.jpg")) {
            try {
                journal().finish(target) { file }
                fail("a write to $target was let through")
            } catch (e: IOException) {
                assertTrue(e.message, e.message!!.startsWith("The record of an earlier unfinished change cannot be read right now"))
            }
        }
        assertEquals(1, records().size)

        readableAgain()
        journal().finish(uri) { file }
        assertArrayEquals(original, file.data)
        assertTrue(records().isEmpty())
    }

    @Test
    fun anEarlierWriteWaitsWhileTheRecordOfALaterOneDoesNotRead() {
        // Two writes to one file, both cut short. The later one has to be taken back first, and
        // today its record does not read: the earlier one must not be judged without it.
        val file = file().apply { killAt = 2 }
        killedWhileWriting(file)
        Thread.sleep(5) // records are ordered by the time in their names
        val later = listOf(BytePatch(100, original.copyOfRange(100, 104), ByteArray(4) { 0x55 }))
        try {
            journal().apply(file.apply { killAt = 3 }, uri, name, later) {}
            fail("the write was meant to be cut short")
        } catch (_: Killed) {
        }
        val found = file.data.copyOf()
        val readableAgain = unreadable(dir.listFiles()!!.maxByOrNull { it.name }!!)

        val today = recover(file)
        assertEquals(listOf(State.PENDING), today.map { it.state })
        assertArrayEquals(found, file.data)
        assertEquals(2, records().size)

        readableAgain()
        recover(file)
        assertArrayEquals(original, file.data)
        assertTrue(records().isEmpty())
    }

    @Test
    fun aFileThatCannotBeOpenedYetKeepsItsRecordForTheNextStart() {
        val file = file().apply { killAt = 2 }
        killedWhileWriting(file)

        val today = journal().recover { throw IOException("the card is not there") }
        assertEquals(listOf(Recovered(name, State.PENDING, "the card is not there")), today)
        assertEquals(1, records().size)

        assertEquals(listOf(Recovered(name, State.REVERTED)), recover(file))
        assertArrayEquals(original, file.data)
        assertTrue(records().isEmpty())
    }

    @Test
    fun aDamagedRecordIsSetAsideAndToldAboutAndTheFileNotTouched() {
        val file = file().apply { killAt = 2 }
        killedWhileWriting(file)
        val record = dir.listFiles()!!.single()
        val good = record.readBytes()
        val found = file.data.copyOf()

        for (damaged in listOf(good.copyOf(good.size - 5), good.copyOf().also { it[20] = (it[20] + 1).toByte() }, "garbage".toByteArray(), ByteArray(0))) {
            record.writeBytes(damaged)

            // It cannot say which file it was for: that some file may hold a half-written date is all there is to tell.
            assertEquals(listOf(Recovered("a file whose record is damaged", State.DAMAGED)), recover(file))

            assertArrayEquals(found, file.data)
            assertEquals(2, file.writes)
            assertFalse(record.exists())
            val aside = File(dir, record.name + ".damaged")
            assertArrayEquals("what is left of it is kept", damaged, aside.readBytes())

            // Told once. It stands in nobody's way from then on, and is not looked at again.
            assertEquals(emptyList<Recovered>(), recover(file))
            journal().finish(uri) { throw AssertionError("a damaged record names no file") }
            assertTrue(aside.isFile)
            assertTrue(aside.delete())
        }
    }

    @Test
    fun ofTheDamagedRecordsSetAsideOnlyTheLatestAreKept() {
        dir.mkdirs()
        val names = (1..25).map { String.format("%013d-abcdefgh.patch", it) }
        names.forEach { File(dir, it).writeText("garbage") }

        assertEquals(25, journal().recover { throw AssertionError("a damaged record names no file") }.size)

        assertEquals(names.takeLast(20).map { "$it.damaged" }, records().sorted())

        // One more, later: the oldest of those kept makes room for it.
        File(dir, String.format("%013d-abcdefgh.patch", 26)).writeText("garbage")
        assertEquals(1, journal().recover { throw AssertionError("a damaged record names no file") }.size)
        assertEquals((7..26).map { String.format("%013d-abcdefgh.patch.damaged", it) }, records().sorted())
    }

    @Test
    fun leftoversOfARecordThatWasNeverFinishedAreRemoved() {
        dir.mkdirs()
        File(dir, "0000000000001-abcdefgh.patch.tmp").writeBytes(ByteArray(10)) // killed while recording: nothing was written to the file yet

        assertEquals(emptyList<Recovered>(), recover(file()))

        assertTrue(records().isEmpty())
    }

    // ---- before the next write to the same file ----------------------------------------------------

    @Test
    fun finishingSettlesWhatIsLeftOnThatFileAndOnNoOther() {
        val photo = file().apply { killAt = 2 }
        val other = file().apply { killAt = 2 }
        killedWhileWriting(photo)
        try {
            journal().apply(other, "content://docs/other.jpg", "other.jpg", patches) {}
        } catch (_: Killed) {
        }
        assertEquals(2, records().size)
        val otherAsLeft = other.data.copyOf()

        journal().finish(uri) { photo }

        assertArrayEquals(original, photo.data)
        assertArrayEquals(otherAsLeft, other.data)
        assertEquals(1, records().size)

        journal().finish(uri) { fail("nothing is left to settle on this file"); photo }
        assertEquals(listOf(Recovered("other.jpg", State.REVERTED)), journal().recover { other })
    }

    @Test
    fun finishingFindsTheFileThroughAnotherPickedFolder() {
        // Written through the folder DCIM; the next write to the photo comes through DCIM/Camera.
        val file = file().apply { killAt = 2 }
        killedWhileWriting(file, target = throughDcim)

        journal().finish(throughCamera) { file }

        assertArrayEquals(original, file.data)
        assertTrue(records().isEmpty())
    }

    @Test
    fun anEarlierWriteWaitsWhileALaterOneToTheSameFileCannotBeSettled() {
        // Two writes to one photo were cut short, the second on top of what the first left.
        val file = file().apply { killAt = 2 }
        killedWhileWriting(file, target = throughDcim)
        Thread.sleep(3) // the records are told apart by the time in their names
        val onTop = listOf(100, 120).map { at ->
            val now = file.data.copyOfRange(at, at + 4)
            BytePatch(at.toLong(), now, ByteArray(4) { (now[it].toInt() xor 0xFF).toByte() })
        }
        file.writes = 0
        try {
            journal().apply(file, throughCamera, name, onTop) {}
            fail("the write was meant to be cut short")
        } catch (_: Killed) {
        }
        assertEquals(2, records().size)

        // The next start cannot open the photo for the later write. The earlier one cannot be
        // judged with the later one still half in the file, and must not lose its record over it.
        var opened = 0
        val today = journal().recover { if (++opened == 1) throw IOException("busy") else file }
        assertEquals(listOf(Recovered(name, State.PENDING, "busy")), today)
        assertEquals(2, records().size)

        // The start after that: the later write is taken back first, then the earlier one.
        assertEquals(listOf(Recovered(name, State.REVERTED), Recovered(name, State.REVERTED)), recover(file))
        assertArrayEquals(original, file.data)
        assertTrue(records().isEmpty())
    }

    @Test
    fun finishingRefusesWhileTheFileCannotBePutRight() {
        val file = file().apply { killAt = 2 }
        killedWhileWriting(file)

        // It cannot be opened, or it cannot be written to: either way nothing new may go into it.
        val broken = FlakyTarget(file.data).apply { failFrom = 1 }
        for (open in listOf<() -> RandomAccessTarget>({ throw IOException("busy") }, { broken })) {
            try {
                journal().finish(uri, open)
                fail("expected a refusal")
            } catch (e: IOException) {
                assertTrue(e.message, e.message!!.startsWith("An earlier change of this file is still unfinished"))
            }
            assertEquals(1, records().size)
        }

        journal().finish(uri) { file }
        assertArrayEquals(original, file.data)
        assertTrue(records().isEmpty())
    }

    @Test
    fun finishingAFileThatIsGoneDropsItsRecord() {
        killedWhileWriting(file().apply { killAt = 2 })

        journal(gone = setOf(uri)).finish(uri) { throw FileNotFoundException("no such document") }

        assertTrue(records().isEmpty())
    }

    @Test
    fun finishingAFileThatDoesNotOpenKeepsItsRecord() {
        killedWhileWriting(file().apply { killAt = 2 })

        try {
            journal().finish(uri) { throw FileNotFoundException("no such document") }
            fail("a file that only fails to open was taken for gone")
        } catch (e: IOException) {
            assertTrue(e.message, e.message!!.startsWith("An earlier change of this file is still unfinished"))
        }
        assertEquals(1, records().size)
    }

    // ---- undo is a write too ---------------------------------------------------------------------

    @Test
    fun anUndoThatGoesThroughGivesTheOriginalAndLeavesNoRecord() {
        val file = FlakyTarget(written.copyOf())

        BytePatch.revert(file, patches, journal().applier(uri, name))

        assertArrayEquals(original, file.data)
        assertTrue(records().isEmpty())
    }

    @Test
    fun anUndoCutShortLeavesTheFileAsItWasBeforeTheUndo() {
        val file = FlakyTarget(written.copyOf()).apply { killAt = 2 }
        try {
            BytePatch.revert(file, patches, journal().applier(uri, name))
            fail("the undo was meant to be cut short")
        } catch (_: Killed) {
        }
        assertFalse(written.contentEquals(file.data))

        assertEquals(listOf(Recovered(name, State.REVERTED)), recover(file))

        assertArrayEquals(written, file.data) // with the date that was being undone, whole again
        assertTrue(records().isEmpty())
    }

    @Test
    fun anUndoThatFailsHalfWayIsTakenBackAtOnce() {
        val file = FlakyTarget(written.copyOf()).apply { failAt = 3 }

        try {
            BytePatch.revert(file, patches, journal().applier(uri, name))
            fail("expected the undo to fail")
        } catch (e: IOException) {
            assertEquals("storage went away", e.message)
        }

        assertArrayEquals(written, file.data)
        assertTrue(records().isEmpty())
    }

    @Test
    fun anUndoStoppedAfterItsLastByteIsDoneWhenAskedForAgain() {
        // Every byte of the undo went in, and the process ended before that could be read back.
        val file = FlakyTarget(written.copyOf()).apply {
            killAt = patches.size
            tornAfter = patches.last().new.size
        }
        try {
            BytePatch.revert(file, patches, journal().applier(uri, name))
            fail("the undo was meant to be cut short")
        } catch (_: Killed) {
        }
        assertArrayEquals(original, file.data)
        assertEquals(1, records().size)

        // Before the next write to the file the journal finds the undo complete and lets it stand.
        journal().finish(uri) { file }
        assertArrayEquals(original, file.data)
        assertTrue(records().isEmpty())

        // The undo is asked for again: as far as the user was told, it failed. It is in the file
        // already, which is not a file changed by someone else, and leaves nothing to write.
        val writes = file.writes
        BytePatch.revert(file, patches, journal().applier(uri, name))

        assertArrayEquals(original, file.data)
        assertEquals(writes, file.writes)
        assertTrue(records().isEmpty())
    }

    // ---- without a journal: a private copy ---------------------------------------------------------

    @Test
    fun aDirectWriteThatFailsIsTakenBackAsWell() {
        val file = file().apply { failAt = 2 }

        try {
            PatchApplier.Direct.run(file, patches) {}
            fail("expected the write to fail")
        } catch (e: IOException) {
            assertEquals("storage went away", e.message)
        }

        assertArrayEquals(original, file.data)
    }

    // ---- what a set of patches has left in a file ---------------------------------------------------

    @Test
    fun theStateOfAFileIsToldFromItsRanges() {
        assertEquals(BytePatch.State.NOT_WRITTEN, BytePatch.stateOf(FlakyTarget(original.copyOf()), patches))
        assertEquals(BytePatch.State.WRITTEN, BytePatch.stateOf(FlakyTarget(written.copyOf()), patches))

        val oneRange = original.copyOf().also { patches[0].new.copyInto(it, 10) }
        assertEquals(BytePatch.State.PARTLY_WRITTEN, BytePatch.stateOf(FlakyTarget(oneRange), patches))
        val torn = original.copyOf().also { it[10] = patches[0].new[0] }
        assertEquals(BytePatch.State.PARTLY_WRITTEN, BytePatch.stateOf(FlakyTarget(torn), patches))

        val foreign = written.copyOf().also { it[61] = (it[61].toInt() xor 0x55).toByte() }
        assertEquals(BytePatch.State.CHANGED, BytePatch.stateOf(FlakyTarget(foreign), patches))
        assertEquals(BytePatch.State.CHANGED, BytePatch.stateOf(FlakyTarget(original.copyOf(152)), patches))

        // Bytes outside the ranges are nobody's business here.
        val elsewhere = written.copyOf().also { it[0] = 99; it[199] = 99 }
        assertEquals(BytePatch.State.WRITTEN, BytePatch.stateOf(FlakyTarget(elsewhere), patches))
    }
}
