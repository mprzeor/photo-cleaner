package pl.przeor.photocleaner.timeline.meta

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import pl.przeor.photocleaner.timeline.io.ContentDigest
import java.io.File
import java.io.IOException

/** What an undo of a whole-file write checks before it puts the kept copy back, and when it can be tried again. */
class DateWriterUndoTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val original = ByteArray(50_000) { (it * 7 % 251).toByte() }
    private val written = ByteArray(32) { 1 }

    private fun undo(copy: File = temp.newFile("1.orig").also { it.writeBytes(original) }) =
        DateWriter.Undo.Original(copy, written, ContentDigest.of(original.inputStream()))

    @Test
    fun `the copy that was put away passes`() {
        undo().requireIntact()
    }

    @Test
    fun `a copy that was cut short, changed or lost is not put back`() {
        val cutShort = temp.newFile("cut").also { it.writeBytes(original.copyOf(20_000)) }
        // The same length: only the content tells.
        val changed = temp.newFile("changed").also { it.writeBytes(original.copyOf().also { bytes -> bytes[30_000]++ }) }
        val lost = File(temp.root, "lost.orig")

        for (copy in listOf(cutShort, changed, lost)) {
            try {
                undo(copy).requireIntact()
                fail("${copy.name} passed")
            } catch (e: DamagedUndoException) {
                assertEquals("The copy of the original kept for the undo is damaged, so the file was left as it is", e.message)
            }
        }
    }

    @Test
    fun `a copy that cannot be read right now is not thereby damaged`() {
        val copy = temp.newFile("1.orig").also { it.writeBytes(original) }
        assumeTrue(copy.setReadable(false) && !copy.canRead())
        try {
            undo(copy).requireIntact()
            fail("an unreadable copy passed")
        } catch (e: DamagedUndoException) {
            fail("taken for damaged")
        } catch (e: IOException) {
            assertTrue(e.message, e.message!!.startsWith("The copy of the original kept for the undo cannot be read right now"))
        } finally {
            copy.setReadable(true)
        }
    }

    @Test
    fun `an undo that failed before anything was written can be tried again`() {
        val whole = undo()
        val inPlace = DateWriter.Undo.Patches(emptyList())
        // The card is out; an earlier unfinished write is in the way.
        for (failure in listOf(IOException("no such document"), IllegalStateException("busy"))) {
            assertTrue(whole.stillPossibleAfter(failure))
            assertTrue(inPlace.stillPossibleAfter(failure))
        }
    }

    @Test
    fun `an undo that can never go through is not offered again`() {
        val whole = undo()
        val inPlace = DateWriter.Undo.Patches(emptyList())

        for (undo in listOf(whole, inPlace)) {
            assertFalse(undo.stillPossibleAfter(FileChangedException()))
            assertFalse(undo.stillPossibleAfter(DamagedUndoException()))
        }
    }

    @Test
    fun `an undo whose copy was handed to the journal is finished there, not here`() {
        val whole = undo()
        // The journal took the copy and the write was then cut short: it completes it on the next start.
        assertTrue(whole.file.delete())

        assertFalse(whole.stillPossibleAfter(IOException("Writing the file was interrupted")))
    }
}
