package pl.przeor.photocleaner.geo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import pl.przeor.photocleaner.geo.meta.FilePatch
import pl.przeor.photocleaner.geo.meta.Mp4TestSupport.withTarget
import pl.przeor.photocleaner.geo.model.GpsData
import pl.przeor.photocleaner.geo.safety.BackupStore
import pl.przeor.photocleaner.geo.safety.SafeWriter
import java.io.File

/** When an undo may take the file for the one that had the old modification time. */
class LeftAloneTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val store by lazy { BackupStore(File(temp.root, "backups")) }
    private val writer by lazy { SafeWriter(store) }
    private val content = ByteArray(5_000) { (it * 7).toByte() }
    private val patch = FilePatch(listOf(FilePatch.Write(100, ByteArray(40) { 0x55 })), content.size.toLong())

    /** The time the write left the file with, and one somebody else left it with. */
    private val ours = 1_700_000_000_000L
    private val theirs = 1_700_000_900_000L

    private fun written(done: SafeWriter.Done, after: Long? = ours) =
        FixOperations.Written(GpsData(50.0, 20.0), done, modifiedBefore = 1_600_000_000_000L, modifiedAfter = after)

    private fun video(after: Long? = ours): FixOperations.Written {
        val file = temp.newFile("VID_1.mp4").also { it.writeBytes(content) }
        return written(withTarget(file) { writer.patch(it, "uri", file.name, plan = { patch }) }, after)
    }

    private fun photo(): FixOperations.Written {
        val file = temp.newFile("IMG_1.jpg").also { it.writeBytes(content) }
        val edited = temp.newFile().also { it.writeBytes(content.reversedArray()) }
        return written(withTarget(file) { writer.replace(it, "uri", file.name) { edited } })
    }

    /** What an undo does right before it writes. */
    private fun FixOperations.Written.undoBegins() {
        store.reopen(done.entry)
        assertFalse(done.entry.isCommitted)
    }

    @Test
    fun `a video is left alone while it has the time the write left`() {
        assertTrue(video().leftAlone { ours })
    }

    @Test
    fun `a video somebody else wrote to is not`() {
        assertFalse(video().leftAlone { theirs })
    }

    @Test
    fun `an attempt that could not reach the file does not decide for the next one`() {
        // The card was out, so the undo failed before it wrote anything. It is back now.
        val written = video()
        assertFalse(written.leftAlone { null })

        assertTrue("the file is as the write left it, and would not get its time back", written.leftAlone { ours })
    }

    @Test
    fun `a video somebody else wrote to after an attempt that failed is not left alone any more`() {
        val written = video()
        assertTrue(written.leftAlone { ours })

        assertFalse("their change would be given the old time", written.leftAlone { theirs })
    }

    @Test
    fun `once an undo has begun to write the answer it started with stands`() {
        // Half-way it has stamped the file itself: the time says nothing about anybody else now.
        for (atTheStart in listOf(ours, theirs)) {
            temp.root.listFiles()!!.forEach { it.deleteRecursively() }
            val written = video()
            val answer = written.leftAlone { atTheStart }
            written.undoBegins()

            assertEquals(answer, written.leftAlone { throw AssertionError("asked for the time the undo itself has set") })
            assertEquals(atTheStart == ours, answer)
        }
    }

    @Test
    fun `the answer that stands is the last one, not the first`() {
        for ((first, last) in listOf(ours to theirs, theirs to ours)) {
            temp.root.listFiles()!!.forEach { it.deleteRecursively() }
            val written = video()
            written.leftAlone { first } // an attempt that failed before it wrote anything
            written.leftAlone { last }
            written.undoBegins()

            assertEquals(last == ours, written.leftAlone { throw AssertionError("asked") })
        }
    }

    @Test
    fun `where the write could not tell the time a video is never taken for left alone`() {
        assertFalse(video(after = null).leftAlone { ours })
        temp.root.listFiles()!!.forEach { it.deleteRecursively() }
        assertFalse(video(after = null).leftAlone { null })
    }

    @Test
    fun `a photo is put back whole or not at all, so its time is not asked for`() {
        val written = photo()

        assertTrue(written.leftAlone { throw AssertionError("asked") })
        written.undoBegins()
        assertTrue(written.leftAlone { throw AssertionError("asked") })
    }
}
