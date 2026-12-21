package pl.przeor.photocleaner.analysis

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

class ImageHasherTest {

    // --- pictures -------------------------------------------------------------------------------

    private class Picture(val w: Int, val h: Int, val pixels: IntArray) {
        fun hash() = ImageHasher.compute(pixels, w, h)
    }

    private fun picture(w: Int, h: Int, color: (x: Int, y: Int) -> Int) =
        Picture(w, h, IntArray(w * h) { color(it % w, it / w) })

    private fun rgb(r: Int, g: Int, b: Int): Int {
        require(r in 0..255 && g in 0..255 && b in 0..255) { "not a colour: $r, $g, $b" }
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }
    private fun gray(v: Int) = rgb(v, v, v)

    /** A smooth "landscape": brightness waves of a few sizes, as [w] × [h] pixels. */
    private fun scene(w: Int, h: Int, brighter: Int = 0) = picture(w, h) { x, y ->
        val u = x.toDouble() / w
        val v = y.toDouble() / h
        gray((120 + 45 * sin(u * 7.0) + 35 * cos(v * 5.0) + 20 * sin((u + v) * 11.0)).roundToInt() + brighter)
    }

    /** A different picture of the same size: other shapes in other places. */
    private fun otherScene(w: Int, h: Int) = picture(w, h) { x, y ->
        val u = x.toDouble() / w
        val v = y.toDouble() / h
        gray((120 + 60 * cos(u * 13.0) * sin(v * 9.0) + 50 * sin(v * 17.0 - u * 3.0)).roundToInt())
    }

    private fun distance(a: Long, b: Long) = Similarity.hamming(a, b)

    // --- average hash ---------------------------------------------------------------------------

    @Test
    fun `a featureless picture hashes to zero`() {
        val black = picture(64, 48) { _, _ -> gray(0) }.hash()
        assertEquals(0L, black.aHash)
        assertEquals(0L, black.dHash)
        assertEquals(0L, black.pHash)
    }

    @Test
    fun `average hash marks the cells brighter than the mean`() {
        // Left half black, right half white: in each of the 8 rows the 4 right-hand cells are set.
        val halves = picture(64, 64) { x, _ -> if (x < 32) gray(0) else gray(255) }.hash()
        assertEquals(0xF0F0F0F0F0F0F0F0uL.toLong(), halves.aHash)

        // Top half white: the first 4 rows (the low 32 bits) are set.
        val top = picture(64, 64) { _, y -> if (y < 32) gray(255) else gray(0) }.hash()
        assertEquals(0x00000000FFFFFFFFL, top.aHash)
    }

    // --- difference hash ------------------------------------------------------------------------

    @Test
    fun `difference hash records where a row gets brighter to the right`() {
        val brighterRight = picture(90, 80) { x, _ -> gray(x * 255 / 89) }.hash()
        val brighterLeft = picture(90, 80) { x, _ -> gray(255 - x * 255 / 89) }.hash()
        val brighterDown = picture(90, 80) { _, y -> gray(y * 255 / 79) }.hash()
        assertEquals(-1L, brighterRight.dHash)
        assertEquals(0L, brighterLeft.dHash)
        assertEquals(0L, brighterDown.dHash)
    }

    @Test
    fun `difference hash has one bit per cell, row by row`() {
        // Only the first row has a step up, between its 3rd and 4th of nine cells: bit 2.
        val step = picture(90, 80) { x, y -> if (y < 10 && x >= 30) gray(200) else gray(0) }.hash()
        assertEquals(1L shl 2, step.dHash)
    }

    // --- perceptual hash ------------------------------------------------------------------------

    @Test
    fun `the same picture gives the same hashes`() {
        val a = scene(160, 120).hash()
        val b = scene(160, 120).hash()
        assertEquals(a.pHash, b.pHash)
        assertEquals(a.dHash, b.dHash)
        assertEquals(a.aHash, b.aHash)
        assertArrayEquals(a.histogram, b.histogram, 0f)
    }

    @Test
    fun `a picture and its smaller copy are near-identical for every hash`() {
        val large = scene(160, 120).hash()
        val small = scene(80, 60).hash()
        // Within the "Strict" preset's limit of 6 bits out of 64.
        assertTrue("pHash ${distance(large.pHash, small.pHash)}", distance(large.pHash, small.pHash) <= 6)
        assertTrue("dHash ${distance(large.dHash, small.dHash)}", distance(large.dHash, small.dHash) <= 6)
        assertTrue("aHash ${distance(large.aHash, small.aHash)}", distance(large.aHash, small.aHash) <= 6)
    }

    @Test
    fun `a brighter copy is still the same picture`() {
        // The same amount of light added everywhere changes no difference between two places,
        // which is all the three hashes look at; a bit or two may flip from rounding alone.
        val normal = scene(160, 120).hash()
        val brighter = scene(160, 120, brighter = 30).hash()
        assertTrue("pHash ${distance(normal.pHash, brighter.pHash)}", distance(normal.pHash, brighter.pHash) <= 2)
        assertTrue("dHash ${distance(normal.dHash, brighter.dHash)}", distance(normal.dHash, brighter.dHash) <= 2)
        assertTrue("aHash ${distance(normal.aHash, brighter.aHash)}", distance(normal.aHash, brighter.aHash) <= 2)
    }

    @Test
    fun `different pictures are far apart`() {
        val a = scene(160, 120).hash()
        val b = otherScene(160, 120).hash()
        // Beyond the "Loose" preset's limit of 16 bits.
        assertTrue("pHash ${distance(a.pHash, b.pHash)}", distance(a.pHash, b.pHash) > 16)
        assertTrue("dHash ${distance(a.dHash, b.dHash)}", distance(a.dHash, b.dHash) > 16)
    }

    @Test
    fun `a mirrored picture is not the same picture`() {
        val a = scene(160, 120)
        val mirrored = picture(a.w, a.h) { x, y -> a.pixels[y * a.w + (a.w - 1 - x)] }
        assertTrue(distance(a.hash().pHash, mirrored.hash().pHash) > 16)
        assertTrue(distance(a.hash().dHash, mirrored.hash().dHash) > 16)
    }

    @Test
    fun `perceptual hash has about half of its bits set`() {
        // Bits are "above the median" of 64 values, so a picture with detail sets close to 32.
        val set = java.lang.Long.bitCount(scene(160, 120).hash().pHash)
        assertTrue("$set bits", set in 28..32)
    }

    // --- colour histogram -----------------------------------------------------------------------

    private fun onlyBin(color: Int): Int {
        val histogram = picture(16, 16) { _, _ -> color }.hash().histogram
        assertEquals(ImageHasher.HIST_BINS, histogram.size)
        val bin = histogram.indices.single { histogram[it] > 0f }
        assertEquals(1f, histogram[bin], 1e-5f)
        return bin
    }

    /** Bin of a colour: 8 hues × 4 saturations × 4 brightness levels. */
    private fun bin(hue: Int, saturation: Int, value: Int) = (hue * 4 + saturation) * 4 + value

    @Test
    fun `a single colour falls into the bin of its hue, saturation and brightness`() {
        assertEquals(bin(hue = 0, saturation = 3, value = 3), onlyBin(rgb(255, 0, 0)))
        assertEquals(bin(hue = 1, saturation = 3, value = 3), onlyBin(rgb(255, 255, 0)))
        assertEquals(bin(hue = 2, saturation = 3, value = 3), onlyBin(rgb(0, 255, 0)))
        assertEquals(bin(hue = 4, saturation = 3, value = 3), onlyBin(rgb(0, 255, 255)))
        assertEquals(bin(hue = 5, saturation = 3, value = 3), onlyBin(rgb(0, 0, 255)))
        // Between blue and red, where the hue angle wraps around: 330°.
        assertEquals(bin(hue = 7, saturation = 3, value = 3), onlyBin(rgb(255, 0, 128)))
    }

    @Test
    fun `greys have no hue and no saturation, only brightness`() {
        assertEquals(bin(0, 0, 0), onlyBin(gray(0)))
        assertEquals(bin(0, 0, 1), onlyBin(gray(100)))
        assertEquals(bin(0, 0, 2), onlyBin(gray(128)))
        assertEquals(bin(0, 0, 3), onlyBin(gray(255)))
    }

    @Test
    fun `darker and paler versions of a colour keep its hue`() {
        assertEquals(bin(hue = 0, saturation = 3, value = 1), onlyBin(rgb(100, 0, 0)))
        assertEquals(bin(hue = 0, saturation = 1, value = 3), onlyBin(rgb(255, 160, 160)))
    }

    @Test
    fun `the histogram is each colour's share of the picture`() {
        val histogram = picture(40, 10) { x, _ -> if (x < 10) rgb(255, 0, 0) else rgb(0, 0, 255) }.hash().histogram
        assertEquals(0.25f, histogram[bin(0, 3, 3)], 1e-5f)
        assertEquals(0.75f, histogram[bin(5, 3, 3)], 1e-5f)
        assertEquals(1f, histogram.sum(), 1e-5f)
    }

    @Test
    fun `the alpha channel does not matter`() {
        val opaque = picture(16, 16) { x, y -> rgb(x * 16, y * 16, 90) }
        val transparent = Picture(16, 16, IntArray(256) { opaque.pixels[it] and 0x00FFFFFF })
        val a = opaque.hash()
        val b = transparent.hash()
        assertEquals(a.pHash, b.pHash)
        assertEquals(a.dHash, b.dHash)
        assertEquals(a.aHash, b.aHash)
        assertArrayEquals(a.histogram, b.histogram, 0f)
    }

    @Test
    fun `colours are weighted as the eye sees them`() {
        // Green looks brighter than red, red brighter than blue. With green on the right of each
        // pair the rows "get brighter to the right"; the other way round they do not.
        val redGreen = picture(90, 80) { x, _ -> if (x < 40) rgb(200, 0, 0) else rgb(0, 200, 0) }.hash()
        val greenRed = picture(90, 80) { x, _ -> if (x < 40) rgb(0, 200, 0) else rgb(200, 0, 0) }.hash()
        val blueRed = picture(90, 80) { x, _ -> if (x < 40) rgb(0, 0, 200) else rgb(200, 0, 0) }.hash()
        // One step, between the 4th and the 5th of nine cells: bit 3 of each row.
        val middleStep = 0x0808080808080808L
        assertEquals(middleStep, redGreen.dHash)
        assertEquals(0L, greenRed.dHash)
        assertEquals(middleStep, blueRed.dHash)
    }

    // --- tiny pictures --------------------------------------------------------------------------

    @Test
    fun `a picture smaller than the hash grids still hashes`() {
        val tiny = picture(3, 2) { x, _ -> gray(x * 100) }.hash()
        // Every row gets brighter to the right wherever two neighbouring cells differ.
        assertTrue(tiny.dHash != 0L)
        assertEquals(1f, tiny.histogram.sum(), 1e-5f)
    }

    // --- resampler ------------------------------------------------------------------------------

    @Test
    fun `resampling averages the pixels of each block`() {
        val src = floatArrayOf(
            1f, 3f, 10f, 20f,
            5f, 7f, 30f, 40f,
            0f, 0f, 8f, 8f,
            0f, 4f, 8f, 8f,
        )
        assertArrayEquals(floatArrayOf(4f, 25f, 1f, 8f), Resampler.areaAverage(src, 4, 4, 2, 2), 0f)
        assertArrayEquals(floatArrayOf(9.5f), Resampler.areaAverage(src, 4, 4, 1, 1), 0f)
    }

    @Test
    fun `resampling to the same size changes nothing`() {
        val src = FloatArray(12) { it * 1.5f }
        assertArrayEquals(src, Resampler.areaAverage(src, 4, 3, 4, 3), 0f)
    }

    @Test
    fun `resampling covers every pixel when the sizes do not divide evenly`() {
        val src = floatArrayOf(
            1f, 2f, 3f,
            4f, 5f, 6f,
            7f, 8f, 9f,
        )
        // Columns and rows split as 1 + 2.
        assertArrayEquals(floatArrayOf(1f, 2.5f, 5.5f, 7f), Resampler.areaAverage(src, 3, 3, 2, 2), 0f)
    }

    @Test
    fun `enlarging repeats pixels`() {
        val src = floatArrayOf(1f, 2f, 3f, 4f)
        assertArrayEquals(
            floatArrayOf(
                1f, 1f, 2f, 2f,
                1f, 1f, 2f, 2f,
                3f, 3f, 4f, 4f,
                3f, 3f, 4f, 4f,
            ),
            Resampler.areaAverage(src, 2, 2, 4, 4), 0f,
        )
    }
}
