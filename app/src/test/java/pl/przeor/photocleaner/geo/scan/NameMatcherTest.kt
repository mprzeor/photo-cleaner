package pl.przeor.photocleaner.geo.scan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.przeor.photocleaner.geo.model.MatchableFile
import pl.przeor.photocleaner.geo.model.Need

class NameMatcherTest {

    private data class F(
        override val name: String,
        override val hasGps: Boolean = false,
        override val isVideo: Boolean = false,
        override val captureTime: Long? = null,
    ) : MatchableFile

    @Test
    fun `stem and extension`() {
        assertEquals("20240501_120000 (0)", NameMatcher.stem("20240501_120000 (0).jpg"))
        assertEquals("jpg", NameMatcher.extension("20240501_120000 (0).jpg"))
        assertEquals("noext", NameMatcher.stem("noext"))
        assertEquals("", NameMatcher.extension("noext"))
        assertEquals(".hidden", NameMatcher.stem(".hidden"))
    }

    @Test
    fun `timestamp key`() {
        assertEquals("20240501_120000", NameMatcher.key("20240501_120000.jpg"))
        assertEquals("20240501_120000", NameMatcher.key("20240501_120000 (0).jpg"))
        assertEquals("20240501_120000", NameMatcher.key("20240501_120000a.mp4"))
        assertNull(NameMatcher.key("IMG_1234.jpg"))
    }

    @Test
    fun `suffix and extension variants are candidates`() {
        assertTrue(NameMatcher.isCandidate("20240501_120000.jpg", "20240501_120000 (0).jpg"))
        assertTrue(NameMatcher.isCandidate("20240501_120000.jpg", "20240501_120000(a).jpg"))
        assertTrue(NameMatcher.isCandidate("20240501_120000 (0).jpg", "20240501_120000.jpg"))
        assertTrue(NameMatcher.isCandidate("20240501_120000.jpg", "20240501_120000.dng"))
        assertTrue(NameMatcher.isCandidate("20240501_120000.mp4", "20240501_120000a.mp4"))
        assertTrue(NameMatcher.isCandidate("IMG_1234.jpg", "IMG_1234 (1).jpg"))
        assertTrue(NameMatcher.isCandidate("IMG_1234.jpg", "IMG_1234-edited.jpg"))
        assertTrue(NameMatcher.isCandidate("IMG_1234.JPG", "img_1234.heic"))
    }

    @Test
    fun `unrelated names are not candidates`() {
        assertFalse(NameMatcher.isCandidate("20240501_120000.jpg", "20240501_120001.jpg"))
        assertFalse(NameMatcher.isCandidate("IMG_1.jpg", "IMG_10.jpg"))
        assertFalse(NameMatcher.isCandidate("20240501_120000.jpg", "20240502_120000 (0).jpg"))
    }

    @Test
    fun `candidates prefer the same type and the closest name`() {
        val a = F("20240501_120000.jpg")
        val pool = listOf(
            F("20240501_120000 (1).jpg", hasGps = true),
            F("20240501_120000 (0).jpg", hasGps = true),
            F("20240501_120000.dng", hasGps = true),                           // closest name
            F("20240501_120000.mp4", hasGps = true, isVideo = true),           // other media type → last
            F("20240501_120000 (2).jpg"),                                      // no GPS → useless
            F("20240501_120001.jpg", hasGps = true),                           // unrelated
        )
        val result = NameMatcher.candidates(a, pool).map { it.name }
        assertEquals(
            listOf("20240501_120000.dng", "20240501_120000 (0).jpg", "20240501_120000 (1).jpg", "20240501_120000.mp4"),
            result,
        )
    }

    @Test
    fun `only files with a position count`() {
        val a = F("IMG_1.jpg")
        val pool = listOf(
            F("IMG_1 (1).jpg"),                               // no GPS → useless
            F("IMG_1 (2).jpg", hasGps = true),                // GPS → useful
        )
        assertEquals(listOf("IMG_1 (2).jpg"), NameMatcher.candidates(a, pool).map { it.name })
    }

    @Test
    fun `the same name in another folder is a candidate`() {
        val a = F("IMG_1234.jpg")                              // e.g. an export without GPS in a subfolder
        val original = F("IMG_1234.jpg", hasGps = true)        // the original, one folder up
        assertEquals(listOf(original), NameMatcher.candidates(a, listOf(a, original)))
    }

    @Test
    fun `the file itself is never its own candidate`() {
        val a = F("20240501_120000.jpg", hasGps = true)
        assertEquals(emptyList<String>(), NameMatcher.candidates(a, listOf(a), setOf(Need.GPS)).map { it.name })
    }
}
