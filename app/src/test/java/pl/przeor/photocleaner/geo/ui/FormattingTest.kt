package pl.przeor.photocleaner.geo.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import pl.przeor.photocleaner.geo.model.GpsData

class FormattingTest {

    @Test
    fun `the picked folder itself has a name of its own`() {
        assertEquals("main folder", formatFolder(""))
    }

    @Test
    fun `one or two levels are shown in full`() {
        assertEquals("Trip", formatFolder("Trip"))
        assertEquals("Trip/Day 1", formatFolder("Trip/Day 1"))
    }

    // ---- what a Match is going to write ---------------------------------------------------------------

    private val exact = GpsData(52.229676, 21.012229, 113.4)

    @Test
    fun `a photo keeps the position as it is`() {
        assertEquals(exact, positionAsStored(isVideo = false, gps = exact))
        assertEquals(
            "Match writes only the GPS position to IMG_1.jpg: 52.22968, 21.01223 (113 m a.s.l.). The file's date is not changed.",
            formatWillWrite("IMG_1.jpg", targetIsVideo = false, gps = exact),
        )
    }

    @Test
    fun `a video is promised what a video can hold`() {
        // Four decimal places and no altitude: the line must not promise more than the file will say.
        assertEquals(GpsData(52.2297, 21.0122), positionAsStored(isVideo = true, gps = exact))
        assertEquals(
            "Match writes only the GPS position to VID_1.mp4: 52.22970, 21.01220 (as a video stores it: four decimal places, no altitude). The file's date is not changed.",
            formatWillWrite("VID_1.mp4", targetIsVideo = true, gps = exact),
        )
    }

    @Test
    fun `a position a video would hold as none is not offered for it`() {
        val nearZero = GpsData(0.00004, -0.00003)

        assertNull(positionAsStored(isVideo = true, gps = nearZero))
        assertEquals(nearZero, positionAsStored(isVideo = false, gps = nearZero))
        assertEquals(
            "A video keeps four decimal places, and this position would be stored as 0, 0 – \"no position\". Choose another proposal or set it on the map",
            formatWillWrite("VID_1.mp4", targetIsVideo = true, gps = nearZero),
        )
        // Half a unit in the fourth place is the first that stays.
        assertEquals(GpsData(0.0001, 0.0), positionAsStored(isVideo = true, gps = GpsData(0.00006, 0.0)))
    }

    @Test
    fun `a proposal without a position says so`() {
        for (isVideo in listOf(false, true)) {
            assertEquals("The selected proposal has no GPS position – choose another one", formatWillWrite("a", isVideo, gps = null))
        }
    }

    @Test
    fun `deeper paths keep the last two levels`() {
        assertEquals("…/Day 1/raw", formatFolder("Trip/Day 1/raw"))
        assertEquals("…/c/d", formatFolder("a/b/c/d"))
    }
}
