package pl.przeor.photocleaner.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaTypesTest {
    @Test
    fun `photos and videos are told by the ending of the name`() {
        for (name in listOf("a.jpg", "A.JPG", "20260131_142530.heic", "raw.dng", "old.cr2", "w.webp")) assertTrue(name, MediaTypes.isImage(name))
        for (name in listOf("a.mp4", "GX010001.MP4", "b.mov", "c.3gp", "d.mkv")) assertTrue(name, MediaTypes.isVideo(name))
        for (name in listOf("notes.txt", "jpg", ".jpg", "a.", "a.jpg.xmp")) assertFalse(name, MediaTypes.isMedia(name))
    }

    @Test
    fun `the type decides what can be written to a file`() {
        assertEquals("image/jpeg", MediaTypes.mimeOf("a.JPEG"))
        assertEquals("application/octet-stream", MediaTypes.mimeOf("notes.txt"))
        assertTrue(MediaTypes.isIsoBmff(MediaTypes.mimeOf("a.mov")))
        assertFalse(MediaTypes.isIsoBmff(MediaTypes.mimeOf("a.mkv")))
        assertTrue(MediaTypes.isHeif(MediaTypes.mimeOf("a.heic")))
        assertFalse(MediaTypes.isHeif(MediaTypes.mimeOf("a.jpg")))
    }
}
