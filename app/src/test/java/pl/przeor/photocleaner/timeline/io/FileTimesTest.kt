package pl.przeor.photocleaner.timeline.io

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.math.abs

class FileTimesTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val moment = 1_714_557_600_000L // 2024-05-01T10:00:00Z

    @Test
    fun `the file gets the time it is given`() {
        val file = temp.newFile("clip.mp4")

        assertTrue(FileTimes.setModified(file, moment))
        assertTrue(abs(file.lastModified() - moment) < 2_000L)
    }

    @Test
    fun `a time before 1970 is refused without an exception`() {
        // The date itself is in the file by then: an exception here would report that write as
        // failed and take the undo away. A scanned old photo is all it takes.
        val file = temp.newFile("clip.mp4")
        file.setLastModified(moment)

        assertFalse(FileTimes.setModified(file, -1_000L))
        assertTrue("the time the file had was lost", abs(file.lastModified() - moment) < 2_000L)
    }

    @Test
    fun `the time a file has now is read from the file`() {
        val file = temp.newFile("clip.mp4")
        file.setLastModified(moment)

        assertEquals(file.lastModified(), FileTimes.modifiedOf(file))
        assertTrue(abs(FileTimes.modifiedOf(file)!! - moment) < 2_000L)
    }

    @Test
    fun `a file that is not there has no time, rather than the year 1970`() {
        // Zero is what the system answers then. Put "back" by an undo, it would date the file 1970.
        assertNull(FileTimes.modifiedOf(File(temp.root, "gone.mp4")))
    }

    @Test
    fun `a file that is not there is a failure, not an exception`() {
        val gone = File(temp.root, "gone.mp4")

        assertFalse(FileTimes.setModified(gone, moment))
        assertEquals(false, gone.exists())
    }
}
