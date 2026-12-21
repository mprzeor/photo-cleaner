package pl.przeor.photocleaner.geo.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MatchableFileTest {
    private class Fake(override val hasGps: Boolean, private val read: Boolean = true) : MatchableFile {
        override val name = "IMG_1.jpg"
        override val isVideo = false
        override val captureTime: Long? = null
        override val positionKnown get() = read
    }

    @Test
    fun `a file without a position needs one and a file with one can give it`() {
        assertEquals(setOf(Need.GPS), Fake(hasGps = false).needs)
        assertFalse(Fake(hasGps = false).provides(Need.GPS))
        assertEquals(emptySet<Need>(), Fake(hasGps = true).needs)
        assertTrue(Fake(hasGps = true).provides(Need.GPS))
    }

    @Test
    fun `a file that could not be read is neither fixed nor a source`() {
        // It may have a position: offering it for a fix would be offering to replace that.
        val unread = Fake(hasGps = false, read = false)

        assertEquals(emptySet<Need>(), unread.needs)
        assertFalse(unread.provides(Need.GPS))
    }

    @Test
    fun `unless a file says otherwise its position is known`() {
        val plain = object : MatchableFile {
            override val name = "a.jpg"
            override val hasGps = false
            override val isVideo = false
            override val captureTime: Long? = null
        }

        assertTrue(plain.positionKnown)
        assertEquals(setOf(Need.GPS), plain.needs)
    }
}
