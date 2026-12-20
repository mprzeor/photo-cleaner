package pl.przeor.photocleaner.analysis

import org.junit.Assert.assertEquals
import org.junit.Test

class SimilarityTest {

    @Test
    fun `hamming counts the bits that differ`() {
        assertEquals(0, Similarity.hamming(0x1234_5678_9ABC_DEF0L, 0x1234_5678_9ABC_DEF0L))
        assertEquals(1, Similarity.hamming(0L, 1L shl 63))
        assertEquals(3, Similarity.hamming(0b1011L, 0b0000L))
        assertEquals(2, Similarity.hamming(0b1010L, 0b0110L))
        assertEquals(64, Similarity.hamming(0L, -1L))
        assertEquals(64, Similarity.hamming(0x5555_5555_5555_5555L, 0x5555_5555_5555_5555L.inv()))
    }

    @Test
    fun `histogram intersection is 1 for the same histogram and 0 for disjoint ones`() {
        val a = floatArrayOf(0.5f, 0.25f, 0.25f, 0f)
        assertEquals(1f, Similarity.histogramIntersection(a, a.copyOf()), 1e-6f)
        assertEquals(0f, Similarity.histogramIntersection(floatArrayOf(1f, 0f), floatArrayOf(0f, 1f)), 0f)
    }

    @Test
    fun `histogram intersection adds up the shared part of every bin`() {
        val a = floatArrayOf(0.5f, 0.3f, 0.2f)
        val b = floatArrayOf(0.2f, 0.3f, 0.5f)
        assertEquals(0.7f, Similarity.histogramIntersection(a, b), 1e-6f)
        assertEquals(0.7f, Similarity.histogramIntersection(b, a), 1e-6f)
    }

    @Test
    fun `histograms of different lengths are compared over the shorter one`() {
        assertEquals(0.5f, Similarity.histogramIntersection(floatArrayOf(0.5f, 0.5f), floatArrayOf(1f)), 0f)
        assertEquals(0f, Similarity.histogramIntersection(floatArrayOf(1f), FloatArray(0)), 0f)
    }

    @Test
    fun `distance between the same point is zero`() {
        assertEquals(0.0, Similarity.distanceMeters(52.2297, 21.0122, 52.2297, 21.0122), 0.0)
    }

    @Test
    fun `one degree of latitude is about 111 km`() {
        assertEquals(111_195.0, Similarity.distanceMeters(0.0, 0.0, 1.0, 0.0), 1.0)
        assertEquals(111_195.0, Similarity.distanceMeters(50.0, 19.0, 51.0, 19.0), 1.0)
    }

    @Test
    fun `a degree of longitude shrinks away from the equator`() {
        assertEquals(111_195.0, Similarity.distanceMeters(0.0, 0.0, 0.0, 1.0), 1.0)
        // cos(60°) = 0.5
        assertEquals(55_597.0, Similarity.distanceMeters(60.0, 0.0, 60.0, 1.0), 5.0)
    }

    @Test
    fun `distance between two cities`() {
        // Warsaw – Kraków, about 252 km as the crow flies.
        val d = Similarity.distanceMeters(52.2297, 21.0122, 50.0647, 19.9450)
        assertEquals(252_000.0, d, 1_500.0)
        assertEquals(d, Similarity.distanceMeters(50.0647, 19.9450, 52.2297, 21.0122), 1e-6)
    }

    @Test
    fun `distance works across the date line`() {
        assertEquals(22_239.0, Similarity.distanceMeters(0.0, 179.9, 0.0, -179.9), 1.0)
    }
}
