package pl.przeor.photocleaner.analysis

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import pl.przeor.photocleaner.data.media.ExifReader
import pl.przeor.photocleaner.vision.Pixels
import pl.przeor.photocleaner.vision.SemanticEmbedder
import pl.przeor.photocleaner.vision.SignatureExtractor
import java.io.File

/**
 * The expensive per-image step. Decodes the picture at a small size (≤ ~160 px on the long
 * edge, using JPEG's native sub-sampling so it is cheap), computes every hash, the colour
 * histogram and the look, and reads EXIF GPS/time. Returns null when the file cannot be decoded.
 */
class FeatureExtractor(private val embedder: SemanticEmbedder?) {

    fun extract(file: File): ImageFeatures? {
        // 1. Read dimensions only.
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds) // returns null by design here
        val fullW = bounds.outWidth
        val fullH = bounds.outHeight
        if (fullW <= 0 || fullH <= 0) return null

        // 2. Decode down-sampled (power-of-two) so the long edge is ≤ TARGET_MAX_DIM.
        var sample = 1
        while (maxOf(fullW, fullH) / sample > TARGET_MAX_DIM) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val stored = BitmapFactory.decodeFile(file.path, opts) ?: return null

        // 3. Metadata, and the picture upright: a portrait photo is often stored lying down, and its
        // edited copy is not.
        val meta = ExifReader.read(file)
        val upright = Matrix().apply { postRotate(meta.rotation.toFloat()) }
        val bitmap = Bitmap.createBitmap(stored, 0, 0, stored.width, stored.height, upright, true)

        // 4. Hashes, histogram and look, the last with the neural model when it could be loaded.
        val (pixels, embedding) = try {
            val argb = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(argb, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            // The model last: MediaPipe recycles the bitmap it was given.
            Pixels(bitmap.width, bitmap.height, argb) to embedder?.embed(bitmap)
        } finally {
            bitmap.recycle()
        }
        val hashes = ImageHasher.compute(pixels.argb, pixels.width, pixels.height)

        return ImageFeatures(
            file = file,
            size = file.length(),
            lastModified = file.lastModified(),
            width = fullW,
            height = fullH,
            aHash = hashes.aHash,
            dHash = hashes.dHash,
            pHash = hashes.pHash,
            histogram = hashes.histogram,
            look = SignatureExtractor.extract(pixels).withEmbedding(embedding),
            latitude = meta.latitude,
            longitude = meta.longitude,
            takenAt = meta.takenAt,
        )
    }

    private companion object {
        const val TARGET_MAX_DIM = 160
    }
}
