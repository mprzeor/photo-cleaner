package pl.przeor.photocleaner.timeline

import org.junit.Assert.assertEquals
import org.junit.Test
import pl.przeor.photocleaner.R
import pl.przeor.photocleaner.files.FileTimes

class UiStateTest {
    @Test
    fun `an undo says so when the modification time could not be put back`() {
        assertEquals(R.string.undo_done_file_time_failed, undoneMessage(FileTimes.Result.FAILED))
    }

    @Test
    fun `an undo says nothing about a modification time that is back`() {
        assertEquals(R.string.undo_done, undoneMessage(FileTimes.Result.UPDATED))
    }
}
