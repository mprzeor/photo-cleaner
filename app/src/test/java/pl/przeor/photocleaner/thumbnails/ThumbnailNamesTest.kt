package pl.przeor.photocleaner.thumbnails

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThumbnailNamesTest {

    @Test
    fun `thumbnails go to the folder of the year the name begins with`() {
        assertEquals("Photos/2026/2026.12 Dubai", ThumbnailNames.targetOf("2026.12 Dubai"))
        assertEquals("Photos/1998/1998", ThumbnailNames.targetOf("1998"))
        assertNull(ThumbnailNames.targetOf("Dubai 2026"))
        assertNull(ThumbnailNames.targetOf("Camera"))
    }

    @Test
    fun `_thumb is the last part of the name`() {
        assertEquals("20261224_101112_thumb.jpg", ThumbnailNames.thumbOf("20261224_101112.jpg"))
        assertEquals("20261224_101112_lr_thumb.jpg", ThumbnailNames.thumbOf("20261224_101112_lr.jpg"))
        assertEquals("a.b_thumb.jpg", ThumbnailNames.thumbOf("a.b.HEIC"))
    }

    @Test
    fun `raw files are told by their extension`() {
        assertTrue(ThumbnailNames.isRaw("a.DNG"))
        assertFalse(ThumbnailNames.isRaw("a.jpg"))
    }

    @Test
    fun `the longer side is at most 2048 and a small photo is not enlarged`() {
        assertEquals(2048 to 1536, ThumbnailNames.fit(4000, 3000))
        assertEquals(1536 to 2048, ThumbnailNames.fit(12240, 16320))
        assertEquals(2048 to 1, ThumbnailNames.fit(20000, 5))
        assertEquals(1080 to 1920, ThumbnailNames.fit(1080, 1920))
    }
}
