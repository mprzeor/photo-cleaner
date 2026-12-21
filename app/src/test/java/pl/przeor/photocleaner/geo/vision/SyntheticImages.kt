package pl.przeor.photocleaner.geo.vision

import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * Small procedurally drawn "photos" for the vision tests: a landscape with a house, a room with a
 * sofa, a city at night. Parameters simulate what a second shot of the same place changes:
 * a shifted framing, a different horizon, another exposure, different sensor noise.
 */
object SyntheticImages {

    fun render(
        width: Int,
        height: Int,
        noise: Int = 0,
        seed: Long = 1L,
        brightness: Float = 1f,
        shade: (fx: Float, fy: Float) -> Int,
    ): Pixels {
        val random = Random(seed)
        val argb = IntArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val c = shade((x + 0.5f) / width, (y + 0.5f) / height)
                var r = (c ushr 16) and 0xFF
                var g = (c ushr 8) and 0xFF
                var b = c and 0xFF
                if (noise > 0) {
                    r += random.nextInt(-noise, noise + 1)
                    g += random.nextInt(-noise, noise + 1)
                    b += random.nextInt(-noise, noise + 1)
                }
                r = (r * brightness).roundToInt().coerceIn(0, 255)
                g = (g * brightness).roundToInt().coerceIn(0, 255)
                b = (b * brightness).roundToInt().coerceIn(0, 255)
                argb[y * width + x] = rgb(r, g, b)
            }
        }
        return Pixels(width, height, argb)
    }

    /** Blue sky, green meadow, a brown house with dark windows. [shift] moves the house (fraction of the width). */
    fun landscape(
        width: Int = 160,
        height: Int = 120,
        shift: Float = 0f,
        horizon: Float = 0.45f,
        brightness: Float = 1f,
        seed: Long = 1L,
        noise: Int = 6,
    ): Pixels = render(width, height, noise, seed, brightness) { fx, fy ->
        val houseLeft = 0.2f + shift
        val houseRight = 0.45f + shift
        when {
            fy >= 0.25f && fy < horizon + 0.1f && fx >= houseLeft && fx < houseRight -> {
                val wx = ((fx - houseLeft) * width).toInt() % 10
                val wy = ((fy - 0.25f) * height).toInt() % 10
                if (wx in 2..4 && wy in 2..4) rgb(40, 40, 60) else rgb(150, 110, 80)
            }
            fy < horizon -> lerp(rgb(110, 170, 240), rgb(200, 220, 245), fy / horizon)
            else -> rgb(60, 140, 50)
        }
    }

    /** Beige walls, dark floor, a red sofa and a picture frame. [shift] moves the furniture. */
    fun room(
        width: Int = 160,
        height: Int = 120,
        shift: Float = 0f,
        brightness: Float = 1f,
        seed: Long = 2L,
        noise: Int = 6,
    ): Pixels = render(width, height, noise, seed, brightness) { fx, fy ->
        when {
            fy >= 0.45f && fy < 0.7f && fx >= 0.3f + shift && fx < 0.7f + shift -> rgb(170, 40, 40)
            fy >= 0.15f && fy < 0.35f && fx >= 0.1f + shift && fx < 0.25f + shift -> rgb(50, 60, 90)
            fy < 0.65f -> rgb(215, 200, 170)
            else -> rgb(90, 60, 40)
        }
    }

    /** Dark sky, grey towers, lit windows. */
    fun nightCity(
        width: Int = 160,
        height: Int = 120,
        seed: Long = 3L,
        noise: Int = 4,
    ): Pixels = render(width, height, noise, seed) { fx, fy ->
        val tower = (fx * 6).toInt()
        val towerTop = 0.3f + (tower * 7 % 5) * 0.08f
        when {
            fy < towerTop -> rgb(10, 10, 25)
            ((fx * width).toInt() * 7 + (fy * height).toInt() * 13) % 17 == 0 -> rgb(240, 220, 120)
            else -> rgb(30, 30, 40)
        }
    }

    /** Horizontal gradient, dark on the left; its mirror image has the opposite structure everywhere. */
    fun gradient(width: Int = 64, height: Int = 64): Pixels = render(width, height) { fx, _ ->
        val v = (fx * 255).roundToInt()
        rgb(v, v, v)
    }

    fun mirrored(p: Pixels): Pixels {
        val out = IntArray(p.argb.size)
        for (y in 0 until p.height) for (x in 0 until p.width) out[y * p.width + x] = p.argb[y * p.width + (p.width - 1 - x)]
        return Pixels(p.width, p.height, out)
    }

    private fun rgb(r: Int, g: Int, b: Int): Int = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

    private fun lerp(a: Int, b: Int, t: Float): Int {
        fun ch(shift: Int): Int {
            val ca = (a ushr shift) and 0xFF
            val cb = (b ushr shift) and 0xFF
            return (ca + (cb - ca) * t).roundToInt().coerceIn(0, 255)
        }
        return rgb(ch(16), ch(8), ch(0))
    }
}
