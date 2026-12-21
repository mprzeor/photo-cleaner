package pl.przeor.photocleaner.geo.vision

import pl.przeor.photocleaner.geo.vision.VisualSignature.Companion.COLOR_BINS
import pl.przeor.photocleaner.geo.vision.VisualSignature.Companion.EDGE_BINS
import pl.przeor.photocleaner.geo.vision.VisualSignature.Companion.EDGE_CELLS
import pl.przeor.photocleaner.geo.vision.VisualSignature.Companion.EDGE_FLAT_BIN
import pl.przeor.photocleaner.geo.vision.VisualSignature.Companion.EDGE_SIZE
import pl.przeor.photocleaner.geo.vision.VisualSignature.Companion.HUE_BINS
import pl.przeor.photocleaner.geo.vision.VisualSignature.Companion.LAYOUT_GRID
import pl.przeor.photocleaner.geo.vision.VisualSignature.Companion.LAYOUT_SIZE
import pl.przeor.photocleaner.geo.vision.VisualSignature.Companion.SAT_BINS
import pl.przeor.photocleaner.geo.vision.VisualSignature.Companion.VAL_BINS
import pl.przeor.photocleaner.geo.vision.VisualSignature.Companion.WORK_SIZE
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Turns a decoded thumbnail into a [VisualSignature]. Pure Kotlin, no Android types.
 *
 * The source is first box-filtered into a [WORK_SIZE]x[WORK_SIZE] image (aspect ratio is not kept,
 * which makes every descriptor comparable between files of different sizes and orientations), then
 * each descriptor is computed from that small image.
 */
object SignatureExtractor {
    /** Sobel magnitude (luminance 0..1) above which a pixel counts as an edge; ≈ a 7 % step between neighbours. */
    internal const val EDGE_THRESHOLD = 0.3f

    /** Below this saturation or value the hue is noise and the pixel is counted as grey. */
    private const val GRAY_SATURATION = 0.12f
    private const val GRAY_VALUE = 0.1f

    private const val W = WORK_SIZE

    private class Rgb(val r: FloatArray, val g: FloatArray, val b: FloatArray)

    fun extract(source: Pixels): VisualSignature {
        val rgb = resample(source)
        val gray = FloatArray(W * W) { luminance(rgb.r[it], rgb.g[it], rgb.b[it]) }
        return VisualSignature(
            dHash = dHash(gray),
            layout = colorLayout(rgb),
            colorHistogram = colorHistogram(rgb),
            edgeHistogram = edgeHistogram(gray),
        )
    }

    /** Box-filter downscale (nearest-neighbour when the source is smaller) into WxW with channels in 0..1. */
    private fun resample(src: Pixels): Rgb {
        val r = FloatArray(W * W)
        val g = FloatArray(W * W)
        val b = FloatArray(W * W)
        for (y in 0 until W) {
            val sy0 = y * src.height / W
            val sy1 = max(sy0 + 1, (y + 1) * src.height / W)
            for (x in 0 until W) {
                val sx0 = x * src.width / W
                val sx1 = max(sx0 + 1, (x + 1) * src.width / W)
                var sr = 0L
                var sg = 0L
                var sb = 0L
                for (sy in sy0 until sy1) {
                    var i = sy * src.width + sx0
                    for (sx in sx0 until sx1) {
                        val p = src.argb[i++]
                        sr += (p ushr 16) and 0xFF
                        sg += (p ushr 8) and 0xFF
                        sb += p and 0xFF
                    }
                }
                val n = ((sy1 - sy0) * (sx1 - sx0) * 255).toFloat()
                val o = y * W + x
                r[o] = sr / n
                g[o] = sg / n
                b[o] = sb / n
            }
        }
        return Rgb(r, g, b)
    }

    /** Classic dHash: 9x8 luminance, one bit per horizontal neighbour pair (`left > right`). */
    internal fun dHash(gray: FloatArray): Long {
        val small = boxResample(gray, W, W, 9, 8)
        var hash = 0L
        for (y in 0 until 8) {
            for (x in 0 until 8) {
                if (small[y * 9 + x] > small[y * 9 + x + 1]) hash = hash or (1L shl (y * 8 + x))
            }
        }
        return hash
    }

    private fun boxResample(src: FloatArray, sw: Int, sh: Int, dw: Int, dh: Int): FloatArray {
        val out = FloatArray(dw * dh)
        for (y in 0 until dh) {
            val sy0 = y * sh / dh
            val sy1 = max(sy0 + 1, (y + 1) * sh / dh)
            for (x in 0 until dw) {
                val sx0 = x * sw / dw
                val sx1 = max(sx0 + 1, (x + 1) * sw / dw)
                var sum = 0f
                for (sy in sy0 until sy1) for (sx in sx0 until sx1) sum += src[sy * sw + sx]
                out[y * dw + x] = sum / ((sy1 - sy0) * (sx1 - sx0))
            }
        }
        return out
    }

    /** Mean Y, Cb, Cr (all 0..1) of every cell of the layout grid. */
    private fun colorLayout(rgb: Rgb): FloatArray {
        val cell = W / LAYOUT_GRID
        val n = (cell * cell).toFloat()
        val out = FloatArray(LAYOUT_SIZE)
        for (cy in 0 until LAYOUT_GRID) {
            for (cx in 0 until LAYOUT_GRID) {
                var r = 0f
                var g = 0f
                var b = 0f
                for (y in cy * cell until (cy + 1) * cell) {
                    for (x in cx * cell until (cx + 1) * cell) {
                        val i = y * W + x
                        r += rgb.r[i]; g += rgb.g[i]; b += rgb.b[i]
                    }
                }
                r /= n; g /= n; b /= n
                val luma = luminance(r, g, b)
                val o = (cy * LAYOUT_GRID + cx) * 3
                out[o] = luma
                out[o + 1] = (0.5f + (b - luma) * 0.564f).coerceIn(0f, 1f)
                out[o + 2] = (0.5f + (r - luma) * 0.713f).coerceIn(0f, 1f)
            }
        }
        return out
    }

    /** HSV histogram, L1-normalised (sums to 1). Grey and very dark pixels go to the dedicated grey bins. */
    private fun colorHistogram(rgb: Rgb): FloatArray {
        val hist = FloatArray(COLOR_BINS)
        for (i in 0 until W * W) hist[colorBin(rgb.r[i], rgb.g[i], rgb.b[i])] += 1f
        val n = (W * W).toFloat()
        for (i in hist.indices) hist[i] /= n
        return hist
    }

    internal fun colorBin(r: Float, g: Float, b: Float): Int {
        val mx = maxOf(r, g, b)
        val mn = minOf(r, g, b)
        val v = mx
        val s = if (mx > 0f) (mx - mn) / mx else 0f
        val valBin = bin(v, VAL_BINS)
        if (v < GRAY_VALUE || s < GRAY_SATURATION) return HUE_BINS * SAT_BINS * VAL_BINS + valBin
        val d = mx - mn
        var h = when (mx) {
            r -> (g - b) / d
            g -> 2f + (b - r) / d
            else -> 4f + (r - g) / d
        } / 6f
        if (h < 0f) h += 1f
        val hueBin = bin(h, HUE_BINS)
        val satBin = bin((s - GRAY_SATURATION) / (1f - GRAY_SATURATION), SAT_BINS)
        return (hueBin * SAT_BINS + satBin) * VAL_BINS + valBin
    }

    /** Per cell: share of pixels whose Sobel edge points in each of 8 directions, or has no edge. Sums to 1. */
    private fun edgeHistogram(gray: FloatArray): FloatArray {
        val hist = FloatArray(EDGE_SIZE)
        val cell = W / EDGE_CELLS
        var counted = 0
        for (y in 1 until W - 1) {
            for (x in 1 until W - 1) {
                val i = y * W + x
                val gx = (gray[i - W + 1] + 2f * gray[i + 1] + gray[i + W + 1]) -
                    (gray[i - W - 1] + 2f * gray[i - 1] + gray[i + W - 1])
                val gy = (gray[i + W - 1] + 2f * gray[i + W] + gray[i + W + 1]) -
                    (gray[i - W - 1] + 2f * gray[i - W] + gray[i - W + 1])
                val magnitude = sqrt(gx * gx + gy * gy)
                val bin = if (magnitude < EDGE_THRESHOLD) EDGE_FLAT_BIN else orientationBin(gx, gy)
                val c = (y / cell) * EDGE_CELLS + (x / cell)
                hist[c * EDGE_BINS + bin] += 1f
                counted++
            }
        }
        for (i in hist.indices) hist[i] /= counted
        return hist
    }

    /** Edge orientation folded to 0..180° (an edge has no sign), split into the 8 direction bins. */
    internal fun orientationBin(gx: Float, gy: Float): Int {
        val pi = PI.toFloat()
        var angle = atan2(gy, gx)   // -π..π
        if (angle < 0f) angle += pi // fold to 0..π
        if (angle >= pi) angle -= pi // exactly π is the same edge as 0
        return ((angle / pi) * (EDGE_BINS - 1)).toInt().coerceIn(0, EDGE_BINS - 2)
    }

    private fun bin(value: Float, bins: Int): Int = (value * bins).toInt().coerceIn(0, bins - 1)

    private fun luminance(r: Float, g: Float, b: Float): Float = 0.299f * r + 0.587f * g + 0.114f * b
}
