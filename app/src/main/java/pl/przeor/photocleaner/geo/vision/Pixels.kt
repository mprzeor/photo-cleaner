package pl.przeor.photocleaner.geo.vision

/**
 * A decoded image as packed ARGB pixels (row-major, `0xAARRGGBB`). Deliberately free of Android
 * types so that [SignatureExtractor] can be unit-tested on the JVM.
 */
class Pixels(val width: Int, val height: Int, val argb: IntArray) {
    init {
        require(width > 0 && height > 0) { "Empty image: ${width}x$height" }
        require(argb.size == width * height) { "Expected ${width * height} pixels, got ${argb.size}" }
    }
}
