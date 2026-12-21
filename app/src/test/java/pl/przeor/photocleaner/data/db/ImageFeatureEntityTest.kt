package pl.przeor.photocleaner.data.db

import android.net.Uri
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.przeor.photocleaner.analysis.ImageHasher
import pl.przeor.photocleaner.data.media.ImageEntry

class ImageFeatureEntityTest {

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    // --- histogram packing ----------------------------------------------------------------------

    @Test
    fun `floats are packed as four big-endian bytes each`() {
        assertArrayEquals(
            bytes(0x3F, 0x80, 0x00, 0x00, 0xC0, 0x20, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00),
            floatArrayOf(1f, -2.5f, 0f).toByteArray(),
        )
        assertArrayEquals(floatArrayOf(1f, -2.5f), bytes(0x3F, 0x80, 0x00, 0x00, 0xC0, 0x20, 0x00, 0x00).toFloatArray(), 0f)
    }

    @Test
    fun `a histogram survives packing and unpacking unchanged`() {
        val histogram = FloatArray(ImageHasher.HIST_BINS) { 1f / (it + 3) }
        val packed = histogram.toByteArray()
        assertEquals(ImageHasher.HIST_BINS * 4, packed.size)
        assertArrayEquals(histogram, packed.toFloatArray(), 0f)
    }

    @Test
    fun `nothing packs to nothing, and stray bytes at the end are ignored`() {
        assertEquals(0, FloatArray(0).toByteArray().size)
        assertEquals(0, ByteArray(0).toFloatArray().size)
        assertArrayEquals(floatArrayOf(1f), bytes(0x3F, 0x80, 0x00, 0x00, 0x7F, 0x7F).toFloatArray(), 0f)
    }

    // --- cache row → what the matcher works with ------------------------------------------------

    private val row = ImageFeatureEntity(
        key = "docs|primary:DCIM/a.jpg",
        uri = "content://docs/document/primary%3ADCIM%2Fa.jpg",
        name = "a.jpg",
        size = 4_200_000L,
        lastModified = 1_700_000_000_000L,
        width = 4000,
        height = 3000,
        aHash = 11L,
        dHash = -22L,
        pHash = 33L,
        histogram = floatArrayOf(0.25f, 0.75f).toByteArray(),
        latitude = 52.2297,
        longitude = 21.0122,
        takenAt = 1_699_999_000_000L,
        failed = false,
    )

    @Test
    fun `a cache row becomes a photo with every value carried over`() {
        val photo = row.toDomain()
        assertEquals("docs|primary:DCIM/a.jpg", photo.key)
        assertEquals(Uri.parse("content://docs/document/primary%3ADCIM%2Fa.jpg"), photo.uri)
        assertEquals("a.jpg", photo.name)
        assertEquals(4_200_000L, photo.size)
        assertEquals(1_700_000_000_000L, photo.lastModified)
        assertEquals(4000, photo.width)
        assertEquals(3000, photo.height)
        assertEquals(11L, photo.aHash)
        assertEquals(-22L, photo.dHash)
        assertEquals(33L, photo.pHash)
        assertArrayEquals(floatArrayOf(0.25f, 0.75f), photo.histogram, 0f)
        assertEquals(52.2297, photo.latitude!!, 0.0)
        assertEquals(21.0122, photo.longitude!!, 0.0)
        assertEquals(1_699_999_000_000L, photo.takenAt)
    }

    @Test
    fun `a photo is dated by EXIF, or by its file when EXIF has no date`() {
        assertEquals(1_699_999_000_000L, row.toDomain().effectiveTime)
        assertEquals(1_700_000_000_000L, row.copy(takenAt = null).toDomain().effectiveTime)
    }

    @Test
    fun `a photo has a location only with both coordinates`() {
        assertTrue(row.toDomain().hasLocation)
        assertFalse(row.copy(latitude = null).toDomain().hasLocation)
        assertFalse(row.copy(longitude = null).toDomain().hasLocation)
        // 0°, 0° is a place, not "unknown".
        assertTrue(row.copy(latitude = 0.0, longitude = 0.0).toDomain().hasLocation)
    }

    @Test
    fun `pixel count does not overflow for huge pictures`() {
        assertEquals(12_000_000L, row.toDomain().pixels)
        assertEquals(2_500_000_000L, row.copy(width = 50_000, height = 50_000).toDomain().pixels)
    }

    // --- a file that could not be read ----------------------------------------------------------

    @Test
    fun `an unreadable file is remembered by size and date so it is not tried again`() {
        val entry = ImageEntry(
            key = "docs|primary:DCIM/broken.heic",
            uri = Uri.parse("content://docs/document/broken"),
            name = "broken.heic",
            size = 123_456L,
            lastModified = 1_650_000_000_000L,
            mimeType = "image/heic",
        )
        val failed = ImageFeatureEntity.failed(entry)
        assertTrue(failed.failed)
        assertEquals("docs|primary:DCIM/broken.heic", failed.key)
        assertEquals("content://docs/document/broken", failed.uri)
        assertEquals("broken.heic", failed.name)
        assertEquals(123_456L, failed.size)
        assertEquals(1_650_000_000_000L, failed.lastModified)
        assertEquals(0, failed.width)
        assertEquals(0, failed.height)
        assertEquals(0, failed.histogram.size)
        assertNull(failed.latitude)
        assertNull(failed.longitude)
        assertNull(failed.takenAt)
    }
}
