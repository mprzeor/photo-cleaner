package pl.przeor.photocleaner.geo.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CompareLayoutTest {

    // A phone held upright: the area left for the two cards after the header, chips and buttons.
    private fun upright(aspects: List<Float?>) =
        CompareLayout.sideBySide(aspects, width = 380f, height = 470f, gap = 10f, chromeWidth = 16f, chromeHeight = 84f)

    private fun wide(aspects: List<Float?>) =
        CompareLayout.sideBySide(aspects, width = 800f, height = 300f, gap = 10f, chromeWidth = 16f, chromeHeight = 84f)

    @Test
    fun `portrait photos go side by side on an upright phone`() {
        assertTrue(upright(listOf(3f / 4f, 3f / 4f)))
        assertTrue(upright(listOf(9f / 16f, 9f / 16f)))
    }

    @Test
    fun `landscape photos are stacked on an upright phone`() {
        assertFalse(upright(listOf(4f / 3f, 4f / 3f)))
        assertFalse(upright(listOf(16f / 9f, 16f / 9f)))
    }

    @Test
    fun `a wide screen always puts them side by side`() {
        assertTrue(wide(listOf(4f / 3f, 4f / 3f)))
        assertTrue(wide(listOf(3f / 4f, 3f / 4f)))
    }

    @Test
    fun `unknown previews are treated as portrait`() {
        assertTrue(upright(listOf(null, null)))
    }

    @Test
    fun `an unknown preview follows the known one`() {
        assertFalse(upright(listOf(4f / 3f, null)))
        assertFalse(upright(listOf(null, 4f / 3f)))
        assertTrue(upright(listOf(3f / 4f, null)))
    }

    @Test
    fun `invalid aspects are ignored`() {
        assertFalse(upright(listOf(0f, 4f / 3f)))
        assertTrue(upright(listOf(-1f, Float.NaN)))
    }

    @Test
    fun `fitted area respects the limiting side`() {
        // Wide box, portrait picture: height limits.
        assertEquals(75f * 100f, CompareLayout.fittedArea(0.75f, 200f, 100f), 0.01f)
        // Tall box, landscape picture: width limits.
        assertEquals(100f * 75f, CompareLayout.fittedArea(4f / 3f, 100f, 200f), 0.01f)
        assertEquals(0f, CompareLayout.fittedArea(1f, 0f, 100f), 0f)
        assertEquals(0f, CompareLayout.fittedArea(1f, 100f, -5f), 0f)
    }
}
