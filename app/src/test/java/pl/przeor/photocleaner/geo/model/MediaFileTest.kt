package pl.przeor.photocleaner.geo.model

import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaFileTest {
    private val photo = MediaFile(
        uri = Uri.parse("content://docs/IMG_1.jpg"),
        name = "IMG_1.jpg",
        folder = "",
        mime = "image/jpeg",
        size = 1234,
        lastModified = 5678,
        isVideo = false,
        gps = null,
        gpsZero = false,
        takenAt = null,
        takenAtSource = DateSource.NONE,
    )

    @Test
    fun `a file that was read and has no position is one to fix`() {
        assertTrue(photo.positionKnown)
        assertEquals(setOf(Need.GPS), photo.needs)
    }

    @Test
    fun `a file that could not be read is left out`() {
        val unread = photo.copy(metadataRead = false)

        assertFalse(unread.positionKnown)
        assertEquals(emptySet<Need>(), unread.needs)
    }

    @Test
    fun `a file whose position may have been hidden from the scan is left out as well`() {
        val hidden = photo.copy(positionHidden = true)

        assertFalse(hidden.positionKnown)
        assertEquals(emptySet<Need>(), hidden.needs)
        assertFalse("and it has no position to give", hidden.provides(Need.GPS))
    }
}
