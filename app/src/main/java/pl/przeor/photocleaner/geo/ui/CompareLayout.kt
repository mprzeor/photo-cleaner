package pl.przeor.photocleaner.geo.ui

import kotlin.math.min

/**
 * Decides how the two preview cards on the review screen share their space: next to each other or
 * one above the other. The split that shows more picture wins, given the aspect ratio
 * (width / height) of each preview once it has been decoded. On a phone held upright, portrait
 * photos end up side by side and landscape photos stacked; a wide screen always gets them side by side.
 */
object CompareLayout {
    /** A phone photo held upright: assumed for a preview that has not been decoded yet. */
    const val DEFAULT_ASPECT = 3f / 4f

    /**
     * @param aspects width / height of the picture in each card, null while unknown.
     * @param width available width and [height] available height, in the same unit as the rest.
     * @param gap space between the two cards.
     * @param chromeWidth horizontal space a card spends on padding.
     * @param chromeHeight vertical space a card spends on padding, caption and metadata lines.
     */
    fun sideBySide(
        aspects: List<Float?>,
        width: Float,
        height: Float,
        gap: Float,
        chromeWidth: Float,
        chromeHeight: Float,
    ): Boolean {
        // Files from one session usually share an orientation, so an unknown one follows a known one.
        val fallback = aspects.firstOrNull { it != null && it > 0f } ?: DEFAULT_ASPECT
        val resolved = aspects.map { if (it != null && it > 0f) it else fallback }
        val rowArea = resolved.sumOf { fittedArea(it, (width - gap) / 2 - chromeWidth, height - chromeHeight).toDouble() }
        val columnArea = resolved.sumOf { fittedArea(it, width - chromeWidth, (height - gap) / 2 - chromeHeight).toDouble() }
        return rowArea > columnArea
    }

    /** Area of a picture with the given aspect ratio scaled to fit the box; 0 when the box is empty. */
    internal fun fittedArea(aspect: Float, boxWidth: Float, boxHeight: Float): Float {
        if (boxWidth <= 0f || boxHeight <= 0f) return 0f
        val w = min(boxWidth, boxHeight * aspect)
        return w * (w / aspect)
    }
}
