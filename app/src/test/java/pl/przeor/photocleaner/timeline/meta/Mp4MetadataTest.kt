package pl.przeor.photocleaner.timeline.meta

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.przeor.photocleaner.timeline.meta.Mp4Samples.ByteArrayTarget
import pl.przeor.photocleaner.timeline.model.CameraVerdict
import pl.przeor.photocleaner.timeline.model.SamsungMarker

class Mp4MetadataTest {
    private fun read(bytes: ByteArray) = Mp4Metadata.read(ByteArrayTarget(bytes))!!

    @Test
    fun readsAndroidManufacturerModelAndVersionKeys() {
        val info = read(Mp4Samples.file(0, manufacturer = "samsung", model = "SM-S918B", androidVersion = "15"))
        assertEquals("samsung", info.make)
        assertEquals("SM-S918B", info.model)
        assertEquals("15", info.androidVersion)
        assertTrue(info.samsungMarkers.isEmpty())
        assertEquals(CameraVerdict.SAMSUNG, info.verdict)
        assertEquals("Samsung SM-S918B", info.displayName)
    }

    @Test
    fun samsungCameraAtomGivesModelMarketingNameAndVerdict() {
        // What a Galaxy S23 Ultra writes: no maker key, but smta/mdln, auth and a top-level sefd atom.
        val info = read(
            Mp4Samples.file(0, androidVersion = "15", author = "Galaxy S23 Ultra", samsungUdta = true, samsungModel = "SM-S918B", samsungTrailer = true),
        )
        assertNull(info.make)
        assertEquals("SM-S918B", info.model)
        assertEquals("Galaxy S23 Ultra", info.marketingName)
        assertEquals(setOf(SamsungMarker.SMTA, SamsungMarker.SEFD), info.samsungMarkers)
        assertEquals(CameraVerdict.SAMSUNG, info.verdict)
        assertEquals("Samsung Galaxy S23 Ultra (SM-S918B)", info.displayName)
    }

    @Test
    fun smtaWithoutModelStillProvesSamsungCamera() {
        val info = read(Mp4Samples.file(0, samsungUdta = true))
        assertNull(info.model)
        assertEquals(setOf(SamsungMarker.SMTA), info.samsungMarkers)
        assertTrue(info.isSamsungGalaxy)
        assertNull(info.displayName)
    }

    @Test
    fun sefDataAloneDoesNotMakeASamsungRecording() {
        // Samsung Gallery's editor adds sefd to any video it saves.
        for (bytes in listOf(Mp4Samples.file(0, samsungTrailer = true), Mp4Samples.file(0, sefdInUdta = true, androidVersion = "13"))) {
            val info = read(bytes)
            assertEquals(setOf(SamsungMarker.SEFD), info.samsungMarkers)
            assertTrue(info.hasOnlySamsungEditData)
            assertEquals(CameraVerdict.UNKNOWN, info.verdict)
            assertFalse(info.isSamsungGalaxy)
        }
    }

    @Test
    fun rawTrailerAfterTheLastAtomIsTolerated() {
        val junk = Mp4Samples.file(0, manufacturer = "samsung") + "SEFH....garbage".toByteArray(Charsets.ISO_8859_1) + "SEFT".toByteArray(Charsets.ISO_8859_1)
        val target = ByteArrayTarget(junk)
        assertEquals(Mp4Samples.OLD_TEXT_DATE, Mp4DateWriter.readDates(target)!!.textDate)
        val info = Mp4Metadata.read(target)!!
        assertEquals("samsung", info.make)
        assertEquals(setOf(SamsungMarker.SEF_TRAILER), info.samsungMarkers)
        assertTrue(info.isSamsungGalaxy)
    }

    @Test
    fun plainFileHasNoMakerAndNoMarkers() {
        val info = read(Mp4Samples.file(0))
        assertNull(info.make)
        assertNull(info.model)
        assertNull(info.androidVersion)
        assertTrue(info.samsungMarkers.isEmpty())
        assertEquals(CameraVerdict.UNKNOWN, info.verdict)
    }

    @Test
    fun oldIphoneItunesTagsNameTheMaker() {
        val info = read(Mp4Samples.file(0, itunesMake = "Apple", itunesModel = "iPhone 4", itunesSoftware = "5.1.1"))
        assertEquals("Apple", info.make)
        assertEquals("iPhone 4", info.model)
        assertEquals("5.1.1", info.software)
        assertEquals(CameraVerdict.OTHER, info.verdict)
        assertEquals("Apple iPhone 4", info.displayName)
    }

    @Test
    fun authorIsOnlyUsedWhenItNamesAGalaxy() {
        assertNull(read(Mp4Samples.file(0, author = "Jane Doe")).marketingName)
        assertEquals(CameraVerdict.UNKNOWN, read(Mp4Samples.file(0, author = "Jane Doe")).verdict)
        assertEquals("Galaxy A54", read(Mp4Samples.file(0, author = "Galaxy A54")).marketingName)
    }

    @Test
    fun extraKeysDoNotDisturbTheDateWriter() {
        val target = ByteArrayTarget(Mp4Samples.file(0, manufacturer = "samsung", model = "SM-S918B", author = "Galaxy S23 Ultra", samsungUdta = true))
        Mp4DateWriter.writeCreationTime(target, 1_714_557_600_000L, java.time.ZoneOffset.UTC)
        val dates = Mp4DateWriter.readDates(target)!!
        assertEquals(1_714_557_600_000L, dates.creationMillis)
        assertEquals("2024-05-01T10:00:00+0000", dates.textDate)
        assertEquals("samsung", Mp4Metadata.read(target)!!.make)
    }
}
