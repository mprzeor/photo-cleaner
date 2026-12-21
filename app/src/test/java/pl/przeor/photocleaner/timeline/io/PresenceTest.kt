package pl.przeor.photocleaner.timeline.io

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.przeor.photocleaner.timeline.io.Presence.Answer

class PresenceTest {

    @Test
    fun `the providers of the phone's own storage are local, for whichever user`() {
        assertTrue(Presence.isLocal("com.android.externalstorage.documents"))
        assertTrue(Presence.isLocal("com.android.providers.media.documents"))
        assertTrue(Presence.isLocal("com.android.providers.downloads.documents"))
        assertTrue(Presence.isLocal("10@com.android.externalstorage.documents"))
        assertFalse(Presence.isLocal("com.example.cloud.documents"))
        assertFalse(Presence.isLocal(null))
    }

    @Test
    fun `a document that answers is never gone`() {
        for (local in listOf(true, false)) {
            for (folder in listOf(Answer.ROW, Answer.NO_ROW, Answer.NOTHING, Answer.UNCLEAR, null)) {
                assertFalse(Presence.isGone(local, Answer.ROW, folder))
            }
        }
    }

    @Test
    fun `an answer that is still loading or failed says nothing`() {
        for (local in listOf(true, false)) {
            assertFalse(Presence.isGone(local, Answer.UNCLEAR, Answer.ROW))
        }
    }

    @Test
    fun `a file on the phone is gone when it does not answer and its folder does`() {
        // The phone's providers answer a missing file with nothing at all.
        for (document in listOf(Answer.NOTHING, Answer.NO_ROW)) {
            assertTrue(Presence.isGone(local = true, document, folder = Answer.ROW))
        }
    }

    @Test
    fun `a file on the phone whose folder does not answer either is not known to be gone`() {
        // A card that is out, a provider that failed for a moment, a picked folder that was
        // removed: they all look like this, and only the last one means that the file is gone.
        for (document in listOf(Answer.NOTHING, Answer.NO_ROW)) {
            for (folder in listOf(Answer.NOTHING, Answer.NO_ROW, Answer.UNCLEAR, null)) {
                assertFalse("$document, $folder", Presence.isGone(local = true, document, folder))
            }
        }
    }

    @Test
    fun `a document in the cloud is gone only when its provider says so while showing the folder`() {
        assertTrue(Presence.isGone(local = false, Answer.NO_ROW, folder = Answer.ROW))

        // No answer at all may be the provider being offline, with the folder served from memory.
        assertFalse(Presence.isGone(local = false, Answer.NOTHING, folder = Answer.ROW))
        // And "no such document" means little while the folder itself does not answer.
        for (folder in listOf(Answer.NO_ROW, Answer.NOTHING, Answer.UNCLEAR, null)) {
            assertFalse("$folder", Presence.isGone(local = false, Answer.NO_ROW, folder))
            assertFalse("$folder", Presence.isGone(local = false, Answer.NOTHING, folder))
        }
        assertEquals(4, Answer.values().size)
    }
}
