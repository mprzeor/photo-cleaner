package pl.przeor.photocleaner.geo

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When a file still counts as the one a write of the Geo part left. */
class FileTimeKeptTest {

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
