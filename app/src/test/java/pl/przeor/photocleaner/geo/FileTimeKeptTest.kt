package pl.przeor.photocleaner.geo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.przeor.photocleaner.timeline.io.FileTimes

/** When the Geo part gives a file back the modification time it had before a write. */
class FileTimeKeptTest {

    /** Stands for setting the file's time: remembers what it was asked for. */
    private class Clock(private val result: FileTimes.Result = FileTimes.Result.UPDATED) {
        val set = ArrayList<Long>()
        fun giveBack(time: Long): FileTimes.Result {
            set += time
            return result
        }
    }

    @Test
    fun `the time is given back once the Duplicates part has forgotten the file`() {
        val clock = Clock()

        assertEquals(FileTimes.Result.UPDATED, timeGivenBack(rowDropped = true, modifiedBefore = 1_700_000_000_000L, giveBack = clock::giveBack))

        assertEquals(listOf(1_700_000_000_000L), clock.set)
    }

    @Test
    fun `what became of the time is passed on as it is`() {
        for (result in FileTimes.Result.entries) {
            assertEquals(result, timeGivenBack(rowDropped = true, modifiedBefore = 5L, giveBack = Clock(result)::giveBack))
        }
    }

    @Test
    fun `a file the Duplicates part could not forget keeps the time of the write`() {
        // With its old time back and its size as it was, the row read before the write would
        // pass for the file as it is now. The stamp of the write is what tells them apart.
        val clock = Clock()

        assertEquals(FileTimes.Result.FAILED, timeGivenBack(rowDropped = false, modifiedBefore = 1_700_000_000_000L, giveBack = clock::giveBack))

        assertTrue("the time was given back all the same", clock.set.isEmpty())
    }

    @Test
    fun `with no time to give back nothing is set and nothing is reported`() {
        val clock = Clock()

        assertNull(timeGivenBack(rowDropped = true, modifiedBefore = null, giveBack = clock::giveBack))
        assertNull(timeGivenBack(rowDropped = false, modifiedBefore = null, giveBack = clock::giveBack))

        assertTrue(clock.set.isEmpty())
    }

    @Test
    fun `a file is as the write left it while it has the time the write left`() {
        assertTrue(leftAsWritten(modifiedAfter = 1_700_000_000_000L, modifiedNow = 1_700_000_000_000L))
    }

    @Test
    fun `a file with another time has been written to since`() {
        // An undo in a video puts back the ranges the write changed. What another program changed
        // elsewhere in the file stays, and the old time would say that nothing had.
        assertFalse(leftAsWritten(modifiedAfter = 1_700_000_000_000L, modifiedNow = 1_700_000_000_001L))
        assertFalse(leftAsWritten(modifiedAfter = 1_700_000_000_000L, modifiedNow = 1_699_999_999_999L))
    }

    @Test
    fun `where the time cannot be told nothing says that the file was left alone`() {
        assertFalse(leftAsWritten(modifiedAfter = null, modifiedNow = 1_700_000_000_000L))
        assertFalse(leftAsWritten(modifiedAfter = 1_700_000_000_000L, modifiedNow = null))
        assertFalse(leftAsWritten(modifiedAfter = null, modifiedNow = null))
    }
}
