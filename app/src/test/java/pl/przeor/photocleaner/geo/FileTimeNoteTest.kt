package pl.przeor.photocleaner.geo

import org.junit.Assert.assertEquals
import org.junit.Test
import pl.przeor.photocleaner.timeline.io.FileTimes

/** What a result line of the Geo part says about the file's modification time. */
class FileTimeNoteTest {
    private val note = ". The time could not be kept"

    @Test
    fun `nothing is added when the time was given back`() {
        assertEquals("", fileTimeNote(FileTimes.Result.UPDATED, note))
    }

    @Test
    fun `nothing is added when the app had no time to give back`() {
        // No access to all files, or a file without a path: how things are on this device, said
        // once where the access is asked for, not after every single write.
        assertEquals("", fileTimeNote(null, note))
    }

    @Test
    fun `the note is added whenever the time was there to give back and was not`() {
        for (result in FileTimes.Result.entries - FileTimes.Result.UPDATED) assertEquals(result.name, note, fileTimeNote(result, note))
    }
}
