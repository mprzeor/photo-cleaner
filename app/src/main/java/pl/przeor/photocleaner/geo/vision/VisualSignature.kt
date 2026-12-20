package pl.przeor.photocleaner.geo.vision

/**
 * Compact description of how a picture looks, built by [SignatureExtractor] from a thumbnail and
 * compared by [VisualSimilarity]. About 2 kB per file, so it is kept for every file of a folder.
 *
 * Four complementary views of the picture:
 *  - [dHash] – 64-bit difference hash of the luminance: catches near-duplicates (bursts, re-exports);
 *  - [layout] – mean Y/Cb/Cr of each cell of a [LAYOUT_GRID]x[LAYOUT_GRID] grid: *where* the colours
 *    are (sky above a meadow, a dark wardrobe on the left, a window on the right);
 *  - [colorHistogram] – HSV histogram of the whole picture: *which* colours are there regardless of
 *    position (the same room, the same clothes, the same vegetation or façade);
 *  - [edgeHistogram] – orientation of the edges per cell of an [EDGE_CELLS]x[EDGE_CELLS] grid: the
 *    structure (vertical lines of a building, a horizon, an interior vs. nature);
 *  - [embedding] – optional neural image embedding from [SemanticEmbedder] (what the scene *is*:
 *    the same kind of building, room or landscape); null when the model was not available.
 */
class VisualSignature(
    val dHash: Long,
    val layout: FloatArray,
    val colorHistogram: FloatArray,
    val edgeHistogram: FloatArray,
    val embedding: FloatArray? = null,
) {
    init {
        require(layout.size == LAYOUT_SIZE) { "layout has ${layout.size} values, expected $LAYOUT_SIZE" }
        require(colorHistogram.size == COLOR_BINS) { "colorHistogram has ${colorHistogram.size} bins, expected $COLOR_BINS" }
        require(edgeHistogram.size == EDGE_SIZE) { "edgeHistogram has ${edgeHistogram.size} values, expected $EDGE_SIZE" }
        require(embedding == null || embedding.isNotEmpty()) { "embedding must not be empty" }
    }

    fun withEmbedding(embedding: FloatArray?): VisualSignature =
        if (embedding === this.embedding) this else VisualSignature(dHash, layout, colorHistogram, edgeHistogram, embedding)

    /** Hue-only view of [colorHistogram] plus one bin for grey/black pixels; robust to lighting changes. */
    val hueProfile: FloatArray = FloatArray(HUE_BINS + 1).also { profile ->
        val perHue = SAT_BINS * VAL_BINS
        for (i in 0 until HUE_BINS * perHue) profile[i / perHue] += colorHistogram[i]
        for (i in 0 until GRAY_BINS) profile[HUE_BINS] += colorHistogram[HUE_BINS * perHue + i]
    }

    companion object {
        /** Side of the square working image everything is computed from. */
        const val WORK_SIZE = 64

        const val LAYOUT_GRID = 8
        const val LAYOUT_SIZE = LAYOUT_GRID * LAYOUT_GRID * 3

        const val HUE_BINS = 12
        const val SAT_BINS = 4
        const val VAL_BINS = 4
        const val GRAY_BINS = 4
        const val COLOR_BINS = HUE_BINS * SAT_BINS * VAL_BINS + GRAY_BINS

        const val EDGE_CELLS = 4
        /** Eight orientation bins (0–180°) plus one for pixels without a noticeable edge. */
        const val EDGE_BINS = 9
        const val EDGE_FLAT_BIN = 8
        const val EDGE_SIZE = EDGE_CELLS * EDGE_CELLS * EDGE_BINS
    }
}
