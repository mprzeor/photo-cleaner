package pl.przeor.photocleaner.timeline.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraInfoTest {
    @Test
    fun samsungByMakeModelMarketingNameOrCameraData() {
        assertTrue(CameraInfo(make = "samsung", model = "SM-S918B").isSamsungGalaxy)
        assertTrue(CameraInfo(make = "SAMSUNG").isSamsungGalaxy)
        assertTrue(CameraInfo(model = "SM-G998B").isSamsungGalaxy)
        assertTrue(CameraInfo(model = "Galaxy S23").isSamsungGalaxy)
        assertTrue(CameraInfo(marketingName = "Galaxy S23 Ultra").isSamsungGalaxy)
        assertTrue(CameraInfo(samsungMarkers = setOf(SamsungMarker.SMTA)).isSamsungGalaxy)
        assertTrue(CameraInfo(samsungMarkers = setOf(SamsungMarker.SEC)).isSamsungGalaxy)
    }

    @Test
    fun otherMakersAreNotSamsung() {
        assertEquals(CameraVerdict.OTHER, CameraInfo(make = "Apple", model = "iPhone 15 Pro").verdict)
        assertEquals(CameraVerdict.OTHER, CameraInfo(make = "Google", model = "Pixel 8").verdict)
        assertEquals(CameraVerdict.OTHER, CameraInfo(model = "Pixel 8").verdict)
        // An iPhone video edited in Samsung Gallery stays an iPhone video.
        assertEquals(CameraVerdict.OTHER, CameraInfo(make = "Apple", samsungMarkers = setOf(SamsungMarker.SEFD)).verdict)
    }

    @Test
    fun unknownWithoutNamesOrCameraData() {
        assertEquals(CameraVerdict.UNKNOWN, CameraInfo().verdict)
        assertEquals(CameraVerdict.UNKNOWN, CameraInfo(make = "", model = "  ").verdict)
        assertEquals(CameraVerdict.UNKNOWN, CameraInfo(androidVersion = "13").verdict)
        val edited = CameraInfo(samsungMarkers = setOf(SamsungMarker.SEFD))
        assertEquals(CameraVerdict.UNKNOWN, edited.verdict)
        assertTrue(edited.hasOnlySamsungEditData)
        assertFalse(CameraInfo(samsungMarkers = setOf(SamsungMarker.SMTA, SamsungMarker.SEFD)).hasOnlySamsungEditData)
        assertFalse(CameraInfo().hasOnlySamsungEditData)
    }

    @Test
    fun displayNameCombinesMakerModelAndMarketingName() {
        assertEquals("Samsung Galaxy S23 Ultra (SM-S918B)", CameraInfo("samsung", "SM-S918B", "Galaxy S23 Ultra").displayName)
        assertEquals("Samsung SM-G998B", CameraInfo(model = "SM-G998B").displayName)
        assertEquals("Apple iPhone 15 Pro", CameraInfo("Apple", "iPhone 15 Pro").displayName)
        assertEquals("Canon EOS R5", CameraInfo("Canon", "Canon EOS R5").displayName)
        assertEquals("Apple", CameraInfo(make = "Apple").displayName)
        assertEquals("Samsung Galaxy A54", CameraInfo(model = "Galaxy A54", marketingName = "galaxy a54").displayName)
        assertNull(CameraInfo().displayName)
        assertNull(CameraInfo(samsungMarkers = setOf(SamsungMarker.SMTA)).displayName)
    }
}
