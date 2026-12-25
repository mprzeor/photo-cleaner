package pl.przeor.photocleaner.timeline.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class CameraFileNameTest {
    private val warsaw = ZoneId.of("Europe/Warsaw")
    private val shot = LocalDateTime.of(2026, 1, 31, 14, 25, 30).atZone(warsaw).toInstant().toEpochMilli()

    @Test
    fun `only the names the camera gives are recognised`() {
        for (name in listOf("20260131_142530.jpg", "20260131_142530.JPG", "20260131_142530.mp4", "20260131_142530.heic")) {
            assertTrue(name, CameraFileName.matches(name))
        }
        val others = listOf(
            "IMG_20260131_142530.jpg", "20260131_142530(0).jpg", "20260131_142530_001.jpg", "20260131142530.jpg",
            "20260131_142530.jpeg", "20260131_142530", "IMG-20260131-WA0001.jpg",
        )
        for (name in others) assertFalse(name, CameraFileName.matches(name))
    }

    @Test
    fun `the new name is the local time of the shot and the extension the file has`() {
        assertEquals("20260131_142530.jpg", CameraFileName.of(shot, warsaw, "IMG-20260131-WA0001.jpg"))
        assertEquals("20260131_142530.jpg", CameraFileName.of(shot, warsaw, "photo.JPEG"))
        assertEquals("20260131_142530.mp4", CameraFileName.of(shot, warsaw, "VID_1.MP4"))
        assertEquals("20260131_132530.jpg", CameraFileName.of(shot, ZoneId.of("UTC"), "photo.jpg"))
    }
}
