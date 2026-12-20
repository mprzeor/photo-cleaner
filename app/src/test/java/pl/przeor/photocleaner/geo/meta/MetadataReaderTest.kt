package pl.przeor.photocleaner.geo.meta

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.przeor.photocleaner.geo.model.GpsData

class MetadataReaderTest {
    private val warsaw = GpsData(52.2297, 21.0122)

    @Test
    fun `finding no position through a view that hides positions says nothing about the file`() {
        assertTrue(MetadataReader.positionHidden(found = null, shown = false))
        // What is left of a position that was taken out can also be 0, 0.
        assertTrue(MetadataReader.positionHidden(found = GpsData(0.0, 0.0), shown = false))
    }

    @Test
    fun `a real position that came through such a view is the file's own`() {
        assertFalse(MetadataReader.positionHidden(found = warsaw, shown = false))
    }

    @Test
    fun `a view that shows positions is taken at its word`() {
        assertFalse(MetadataReader.positionHidden(found = null, shown = true))
        assertFalse(MetadataReader.positionHidden(found = GpsData(0.0, 0.0), shown = true))
        assertFalse(MetadataReader.positionHidden(found = warsaw, shown = true))
    }
}
