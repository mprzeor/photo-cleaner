package pl.przeor.photocleaner.geo.vision

import pl.przeor.photocleaner.geo.vision.VisualSignature.Companion.LAYOUT_SIZE
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Scores how alike two [VisualSignature]s are, 0 (nothing in common) to 1 (the same picture).
 *
 * Two engines contribute:
 *  - the **classic** part, a weighted mix of four partial similarities, each 0..1:
 *    colour (histogram intersection of the HSV histograms, blended with the hue-only profile so a
 *    darker or brighter shot of the same place still scores well), layout (how close the mean
 *    colours of the grid cells are, luminance centred per picture), edges (intersection of the
 *    edge-orientation histograms) and structure (agreement of the difference hashes; random
 *    pictures agree on about half the bits, which maps to 0);
 *  - the **semantic** part, when both files carry a neural embedding: the cosine similarity of
 *    the MobileNet V3 vectors, rescaled so that [COSINE_FLOOR] means "unrelated" and
 *    [COSINE_CEILING] "the same scene". Embeddings of such networks are never orthogonal – even
 *    unrelated photos share a good deal of cosine – hence the floor.
 *
 * With embeddings the score is [W_SEMANTIC] semantic + the rest classic; without, classic alone.
 * Calibration: unrelated photos usually land around 0.1–0.35, the same place or room shot again
 * around 0.5–0.8, bursts and re-exports above 0.85.
 */
object VisualSimilarity {
    /** Minimum score for a file to be proposed because of its looks alone. */
    const val THRESHOLD = 0.45f

    /** Above this the two pictures are practically the same frame. */
    const val NEAR_DUPLICATE = 0.85f

    /** Cosine of the embeddings at or below which two pictures count as semantically unrelated. */
    const val COSINE_FLOOR = 0.45f

    /** Cosine of the embeddings at or above which two pictures count as the same scene. */
    const val COSINE_CEILING = 0.90f

    /** Weight of the semantic part when both files have an embedding. */
    const val W_SEMANTIC = 0.55f

    private const val W_COLOR = 0.35f
    private const val W_LAYOUT = 0.30f
    private const val W_EDGES = 0.20f
    private const val W_STRUCTURE = 0.15f

    class Breakdown(
        val color: Float,
        val layout: Float,
        val edges: Float,
        val structure: Float,
        /** Rescaled cosine of the neural embeddings, null when either file has none. */
        val semantic: Float?,
    ) {
        /** The classic descriptors alone. */
        val classic: Float = (W_COLOR * color + W_LAYOUT * layout + W_EDGES * edges + W_STRUCTURE * structure).coerceIn(0f, 1f)

        val score: Float = if (semantic == null) classic else (W_SEMANTIC * semantic + (1f - W_SEMANTIC) * classic).coerceIn(0f, 1f)
    }

    fun score(a: VisualSignature, b: VisualSignature): Float = compare(a, b).score

    fun compare(a: VisualSignature, b: VisualSignature): Breakdown {
        val color = 0.6f * intersection(a.colorHistogram, b.colorHistogram) + 0.4f * intersection(a.hueProfile, b.hueProfile)

        // Luminance is compared relative to each picture's own mean, so a brighter or darker
        // exposure of the same framing still matches; the absolute level is left to the colour part.
        val cells = LAYOUT_SIZE / 3
        val meanA = meanLuma(a.layout)
        val meanB = meanLuma(b.layout)
        var dLuma = 0f
        var dChroma = 0f
        for (i in 0 until LAYOUT_SIZE step 3) {
            dLuma += abs((a.layout[i] - meanA) - (b.layout[i] - meanB))
            dChroma += abs(a.layout[i + 1] - b.layout[i + 1]) + abs(a.layout[i + 2] - b.layout[i + 2])
        }
        dLuma /= cells
        dChroma /= cells * 2
        val layout = (1f - 2.5f * dLuma - 6f * dChroma).coerceIn(0f, 1f)

        val edges = intersection(a.edgeHistogram, b.edgeHistogram)
        val structure = (1f - hamming(a.dHash, b.dHash) / 32f).coerceIn(0f, 1f)

        val ea = a.embedding
        val eb = b.embedding
        val semantic = if (ea != null && eb != null && ea.size == eb.size) semantic(cosine(ea, eb)) else null
        return Breakdown(color, layout, edges, structure, semantic)
    }

    /** Maps a cosine similarity of two embeddings to 0..1 between [COSINE_FLOOR] and [COSINE_CEILING]. */
    fun semantic(cosine: Float): Float = ((cosine - COSINE_FLOOR) / (COSINE_CEILING - COSINE_FLOOR)).coerceIn(0f, 1f)

    /** Cosine similarity of two vectors of the same length; tolerates vectors that are not unit length. */
    internal fun cosine(a: FloatArray, b: FloatArray): Float {
        var dot = 0f
        var na = 0f
        var nb = 0f
        for (i in a.indices) {
            dot += a[i] * b[i]
            na += a[i] * a[i]
            nb += b[i] * b[i]
        }
        val denominator = sqrt(na) * sqrt(nb)
        return if (denominator > 0f) (dot / denominator).coerceIn(-1f, 1f) else 0f
    }

    private fun meanLuma(layout: FloatArray): Float {
        var sum = 0f
        for (i in 0 until LAYOUT_SIZE step 3) sum += layout[i]
        return sum / (LAYOUT_SIZE / 3)
    }

    /** Histogram intersection of two L1-normalised histograms: 1 when identical, 0 when disjoint. */
    internal fun intersection(a: FloatArray, b: FloatArray): Float {
        var sum = 0f
        for (i in a.indices) sum += min(a[i], b[i])
        return sum.coerceIn(0f, 1f)
    }

    internal fun hamming(a: Long, b: Long): Int = java.lang.Long.bitCount(a xor b)
}
