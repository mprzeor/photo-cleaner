package pl.przeor.photocleaner.geo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import pl.przeor.photocleaner.geo.model.GpsData

class PositionTheScanMissedTest {
    private val warsaw = GpsData(52.2297, 21.0122, 110.0)

    @Test
    fun `a position in a file the scan found without one must not be written over`() {
        // The scan was handed the photo with its position taken out; the file itself has one.
        assertEquals(warsaw, positionTheScanMissed(known = null, found = warsaw))
        assertEquals(GpsData(0.0, 21.0), positionTheScanMissed(known = null, found = GpsData(0.0, 21.0)))
    }

    @Test
    fun `a file without a position, or with the one that means none, is what the scan offers to fix`() {
        assertNull(positionTheScanMissed(known = null, found = null))
        assertNull(positionTheScanMissed(known = null, found = GpsData(0.0, 0.0)))
        assertNull(positionTheScanMissed(known = null, found = GpsData(0.0, 0.0, 12.0)))
    }

    @Test
    fun `a position the scan knew of is nothing it missed`() {
        assertNull(positionTheScanMissed(known = warsaw, found = warsaw))
        assertNull(positionTheScanMissed(known = warsaw, found = GpsData(1.0, 2.0)))
    }
}
