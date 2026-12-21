package pl.przeor.photocleaner.geo.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.przeor.photocleaner.geo.vision.SyntheticImages.gradient
import pl.przeor.photocleaner.geo.vision.SyntheticImages.landscape
import pl.przeor.photocleaner.geo.vision.SyntheticImages.mirrored
import pl.przeor.photocleaner.geo.vision.SyntheticImages.nightCity
import pl.przeor.photocleaner.geo.vision.SyntheticImages.room

class VisualSimilarityTest {

    private fun sig(p: Pixels) = SignatureExtractor.extract(p)
    private fun score(a: Pixels, b: Pixels) = VisualSimilarity.score(sig(a), sig(b))

    @Test
    fun `identical pictures score 1`() {
        val a = sig(landscape())
        val b = sig(landscape())
        assertEquals(1f, VisualSimilarity.score(a, b), 1e-5f)
        assertEquals(0, VisualSimilarity.hamming(a.dHash, b.dHash))
        val parts = VisualSimilarity.compare(a, b)
        assertEquals(1f, parts.color, 1e-5f)
        assertEquals(1f, parts.layout, 1e-5f)
        assertEquals(1f, parts.edges, 1e-5f)
        assertEquals(1f, parts.structure, 1e-5f)
    }

    @Test
    fun `histograms are normalised and the layout stays in range`() {
        for (p in listOf(landscape(), room(), nightCity(), gradient())) {
            val s = sig(p)
            assertEquals(1f, s.colorHistogram.sum(), 1e-4f)
            assertEquals(1f, s.edgeHistogram.sum(), 1e-4f)
            assertEquals(1f, s.hueProfile.sum(), 1e-4f)
            assertTrue(s.layout.all { it in 0f..1f })
            assertEquals(VisualSignature.LAYOUT_SIZE, s.layout.size)
            assertEquals(VisualSignature.COLOR_BINS, s.colorHistogram.size)
            assertEquals(VisualSignature.EDGE_SIZE, s.edgeHistogram.size)
        }
    }

    @Test
    fun `the same place shot again is above the threshold`() {
        val again = landscape(shift = 0.08f, horizon = 0.42f, brightness = 1.08f, seed = 7L)
        val landscapeScore = score(landscape(), again)
        assertTrue("landscape again: $landscapeScore", landscapeScore >= VisualSimilarity.THRESHOLD)

        val roomScore = score(room(), room(shift = 0.06f, brightness = 0.9f, seed = 9L))
        assertTrue("room again: $roomScore", roomScore >= VisualSimilarity.THRESHOLD)
    }

    @Test
    fun `resolution and aspect of the source do not matter much`() {
        val big = landscape(width = 320, height = 240)
        val small = landscape(width = 96, height = 72)
        val portrait = landscape(width = 120, height = 160)
        assertTrue(score(big, small) >= 0.8f)
        assertTrue(score(big, portrait) >= VisualSimilarity.THRESHOLD)
    }

    @Test
    fun `different scenes are below the threshold and below the same scene`() {
        val sameScene = score(landscape(), landscape(shift = 0.08f, horizon = 0.42f, brightness = 1.08f, seed = 7L))
        val pairs = listOf(
            "landscape vs room" to score(landscape(), room()),
            "landscape vs night" to score(landscape(), nightCity()),
            "room vs night" to score(room(), nightCity()),
        )
        for ((label, s) in pairs) {
            assertTrue("$label: $s", s < VisualSimilarity.THRESHOLD)
            assertTrue("$label: $s vs same scene $sameScene", s < sameScene)
        }
    }

    @Test
    fun `mirroring flips the structure hash`() {
        val a = sig(gradient())
        val b = sig(mirrored(gradient()))
        assertEquals(64, VisualSimilarity.hamming(a.dHash, b.dHash))
        assertEquals(0f, VisualSimilarity.compare(a, b).structure, 1e-5f)
        // Same colours and edges though: the colour part stays high.
        assertTrue(VisualSimilarity.compare(a, b).color > 0.95f)
    }

    @Test
    fun `brighter copy keeps most of the score`() {
        // A 20 % exposure change moves pixels between value bins of the colour histogram,
        // but the hue profile and the mean-centred layout keep the pair clearly matched.
        val brighter = score(landscape(), landscape(brightness = 1.2f))
        val darker = score(landscape(), landscape(brightness = 0.7f))
        assertTrue("brighter: $brighter", brighter >= 0.7f)
        assertTrue("darker: $darker", darker >= 0.6f)
    }

    @Test
    fun `colour bins separate hue, grey and black`() {
        val grayBase = VisualSignature.HUE_BINS * VisualSignature.SAT_BINS * VisualSignature.VAL_BINS
        assertTrue(SignatureExtractor.colorBin(0.5f, 0.5f, 0.5f) >= grayBase)   // grey
        assertTrue(SignatureExtractor.colorBin(0.05f, 0.0f, 0.0f) >= grayBase)  // too dark for a hue
        val red = SignatureExtractor.colorBin(1f, 0f, 0f)
        val green = SignatureExtractor.colorBin(0f, 1f, 0f)
        val blue = SignatureExtractor.colorBin(0f, 0f, 1f)
        assertTrue(red < grayBase && green < grayBase && blue < grayBase)
        assertTrue(setOf(red, green, blue).size == 3)
    }

    @Test
    fun `edge orientation is folded to 180 degrees`() {
        assertEquals(SignatureExtractor.orientationBin(1f, 0f), SignatureExtractor.orientationBin(-1f, 0f))
        assertEquals(SignatureExtractor.orientationBin(0f, 1f), SignatureExtractor.orientationBin(0f, -1f))
        assertTrue(SignatureExtractor.orientationBin(1f, 0f) != SignatureExtractor.orientationBin(0f, 1f))
    }

    @Test
    fun `pixels validate their size`() {
        assertThrows(IllegalArgumentException::class.java) { Pixels(4, 4, IntArray(15)) }
        assertThrows(IllegalArgumentException::class.java) { Pixels(0, 4, IntArray(0)) }
    }

    // --- neural embeddings ---

    private fun embedding(vararg values: Float) = values

    @Test
    fun `semantic mapping rescales the cosine between floor and ceiling`() {
        assertEquals(0f, VisualSimilarity.semantic(VisualSimilarity.COSINE_FLOOR), 1e-6f)
        assertEquals(0f, VisualSimilarity.semantic(0.1f), 1e-6f)
        assertEquals(1f, VisualSimilarity.semantic(VisualSimilarity.COSINE_CEILING), 1e-6f)
        assertEquals(1f, VisualSimilarity.semantic(1f), 1e-6f)
        val middle = (VisualSimilarity.COSINE_FLOOR + VisualSimilarity.COSINE_CEILING) / 2
        assertEquals(0.5f, VisualSimilarity.semantic(middle), 1e-6f)
    }

    @Test
    fun `cosine handles unnormalised vectors and degenerate input`() {
        assertEquals(1f, VisualSimilarity.cosine(embedding(2f, 0f), embedding(5f, 0f)), 1e-6f)
        assertEquals(0f, VisualSimilarity.cosine(embedding(1f, 0f), embedding(0f, 3f)), 1e-6f)
        assertEquals(-1f, VisualSimilarity.cosine(embedding(1f, 1f), embedding(-2f, -2f)), 1e-6f)
        assertEquals(0f, VisualSimilarity.cosine(embedding(0f, 0f), embedding(1f, 1f)), 1e-6f)
    }

    @Test
    fun `matching embeddings lift two different-looking pictures above the threshold`() {
        val same = embedding(0.6f, 0.8f, 0f)
        val a = sig(landscape()).withEmbedding(same)
        val b = sig(room()).withEmbedding(same)
        val parts = VisualSimilarity.compare(a, b)
        assertEquals(1f, parts.semantic!!, 1e-6f)
        assertTrue("classic should stay low: ${parts.classic}", parts.classic < VisualSimilarity.THRESHOLD)
        assertTrue("combined: ${parts.score}", parts.score >= VisualSimilarity.THRESHOLD)
        assertEquals(VisualSimilarity.W_SEMANTIC * 1f + (1f - VisualSimilarity.W_SEMANTIC) * parts.classic, parts.score, 1e-6f)
    }

    @Test
    fun `unrelated embeddings pull a similar-looking pair down`() {
        val a = sig(landscape()).withEmbedding(embedding(1f, 0f, 0f))
        val b = sig(landscape(shift = 0.08f, horizon = 0.42f, brightness = 1.08f, seed = 7L)).withEmbedding(embedding(0f, 1f, 0f))
        val parts = VisualSimilarity.compare(a, b)
        assertEquals(0f, parts.semantic!!, 1e-6f)
        assertTrue(parts.score < parts.classic)
        assertEquals((1f - VisualSimilarity.W_SEMANTIC) * parts.classic, parts.score, 1e-6f)
    }

    @Test
    fun `without an embedding on both sides the classic score is used`() {
        val plain = sig(landscape())
        val withVector = sig(landscape(shift = 0.08f, seed = 7L)).withEmbedding(embedding(1f, 0f))
        val parts = VisualSimilarity.compare(plain, withVector)
        assertEquals(null, parts.semantic)
        assertEquals(parts.classic, parts.score, 1e-6f)
        // Vectors of different lengths (another model) are ignored too.
        val other = sig(landscape()).withEmbedding(embedding(1f, 0f, 0f))
        assertEquals(null, VisualSimilarity.compare(withVector, other).semantic)
    }

    @Test
    fun `withEmbedding keeps the classic descriptors and validates the vector`() {
        val base = sig(room())
        val extended = base.withEmbedding(embedding(0.5f, 0.5f))
        assertEquals(base.dHash, extended.dHash)
        assertTrue(base.layout.contentEquals(extended.layout))
        assertTrue(base === base.withEmbedding(null))
        assertThrows(IllegalArgumentException::class.java) { base.withEmbedding(FloatArray(0)) }
    }
}
