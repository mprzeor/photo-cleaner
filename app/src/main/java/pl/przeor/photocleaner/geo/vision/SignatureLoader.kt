package pl.przeor.photocleaner.geo.vision

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Point
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.DocumentsContract
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.exifinterface.media.ExifInterface
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Produces the [VisualSignature] of a photo or video on Android. A small preview is enough:
 * first the thumbnail the documents provider already has (fast, handles HEIC/RAW/video, correctly
 * oriented), otherwise a sub-sampled decode of the image or a frame of the video. The same preview
 * feeds the classic descriptors ([SignatureExtractor]) and, when available, the neural
 * [SemanticEmbedder]. Returns null for anything that cannot be previewed – the file then simply
 * takes no part in the visual matching.
 */
class SignatureLoader(private val context: Context, private val embedder: SemanticEmbedder? = null) {

    /** Everything the diagnostics want to know about one file's analysis. */
    data class Loaded(
        val signature: VisualSignature?,
        /** How the preview was obtained (provider thumbnail, decoder, video frame); null when none could be. */
        val source: String?,
        val width: Int,
        val height: Int,
        val previewMillis: Long,
        val embedMillis: Long,
        val error: String?,
    ) {
        val embedded: Boolean get() = signature?.embedding != null
    }

    fun load(uri: Uri, isVideo: Boolean): VisualSignature? = loadDetailed(uri, isVideo).signature

    fun loadDetailed(uri: Uri, isVideo: Boolean): Loaded {
        val started = SystemClock.elapsedRealtime()
        val preview = try {
            loadBitmap(uri, isVideo)
        } catch (e: Exception) {
            Log.d(TAG, "No preview for $uri: $e")
            return Loaded(null, null, 0, 0, SystemClock.elapsedRealtime() - started, 0, "${e.javaClass.simpleName}: ${e.message}")
        } ?: return Loaded(null, null, 0, 0, SystemClock.elapsedRealtime() - started, 0, "no preview")
        val bitmap = prepare(preview.first)
        val previewMillis = SystemClock.elapsedRealtime() - started
        try {
            val classic = SignatureExtractor.extract(bitmap.toPixels())
            val embedStarted = SystemClock.elapsedRealtime()
            val embedding = embedder?.embed(bitmap)
            return Loaded(
                signature = classic.withEmbedding(embedding),
                source = preview.second,
                width = bitmap.width,
                height = bitmap.height,
                previewMillis = previewMillis,
                embedMillis = if (embedder != null) SystemClock.elapsedRealtime() - embedStarted else 0,
                error = if (embedder != null && embedding == null) "embedding failed" else null,
            )
        } catch (e: Exception) {
            Log.d(TAG, "Cannot analyse $uri: $e")
            return Loaded(null, preview.second, bitmap.width, bitmap.height, previewMillis, 0, "${e.javaClass.simpleName}: ${e.message}")
        } finally {
            bitmap.recycle()
        }
    }

    /** The preview bitmap and a short description of where it came from. */
    private fun loadBitmap(uri: Uri, isVideo: Boolean): Pair<Bitmap, String>? {
        var thumbnailProblem: String? = null
        if (DocumentsContract.isDocumentUri(context, uri)) {
            try {
                DocumentsContract.getDocumentThumbnail(context.contentResolver, uri, Point(THUMB, THUMB), null)
                    ?.let { return it to "provider thumbnail" }
                thumbnailProblem = "provider gave no thumbnail"
            } catch (e: Exception) {
                thumbnailProblem = "provider thumbnail: ${e.javaClass.simpleName}"
            }
        }
        val fallback = if (isVideo) videoFrame(uri)?.let { it to "video frame" } else decodePhoto(uri)
        return fallback?.let { (bitmap, source) -> bitmap to (thumbnailProblem?.let { "$source ($it)" } ?: source) }
    }

    private fun decodePhoto(uri: Uri): Pair<Bitmap, String>? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) return decodeWithImageDecoder(uri) to "ImageDecoder"
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        // A bounds-only pass returns no bitmap by design, so only a missing stream ends it here.
        (resolver.openInputStream(uri) ?: return null).use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val options = BitmapFactory.Options().apply { inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight) }
        val bitmap = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) } ?: return null
        return rotateByExif(bitmap, uri) to "BitmapFactory"
    }

    /** ImageDecoder applies the EXIF orientation itself and decodes HEIC. */
    @RequiresApi(Build.VERSION_CODES.P)
    private fun decodeWithImageDecoder(uri: Uri): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetSampleSize(sampleSize(info.size.width, info.size.height))
        }

    private fun rotateByExif(bitmap: Bitmap, uri: Uri): Bitmap {
        val exif = try {
            context.contentResolver.openInputStream(uri)?.use { ExifInterface(it) }
        } catch (e: Exception) {
            null
        } ?: return bitmap
        val degrees = exif.rotationDegrees
        val flipped = exif.isFlipped
        if (degrees == 0 && !flipped) return bitmap
        val matrix = Matrix().apply {
            if (flipped) preScale(-1f, 1f)
            postRotate(degrees.toFloat())
        }
        val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (rotated !== bitmap) bitmap.recycle()
        return rotated
    }

    /** A frame at 10 % of the clip – the same one the preview in the UI shows. */
    private fun videoFrame(uri: Uri): Bitmap? {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val timeUs = if (durationMs > 0) durationMs * 100L else 1_000_000L
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                retriever.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, THUMB, THUMB)
            } else {
                retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            }
        } finally {
            retriever.release()
        }
    }

    /** Largest power-of-two sub-sampling that keeps the longer side at least [THUMB] pixels. */
    private fun sampleSize(width: Int, height: Int): Int {
        var sample = 1
        while (max(width, height) / (sample * 2) >= THUMB) sample *= 2
        return sample
    }

    /**
     * A software ARGB_8888 bitmap no larger than [MAX_SIDE] – what both `getPixels` and MediaPipe
     * need (hardware bitmaps cannot be read, video frames come as RGB_565). Recycles the input when
     * it had to be replaced.
     */
    private fun prepare(source: Bitmap): Bitmap {
        var bitmap = source
        if (bitmap.config != Bitmap.Config.ARGB_8888) {
            val copy = bitmap.copy(Bitmap.Config.ARGB_8888, false)
            if (copy != null && copy !== bitmap) {
                bitmap.recycle()
                bitmap = copy
            }
        }
        val longest = max(bitmap.width, bitmap.height)
        if (longest > MAX_SIDE) {
            val scale = MAX_SIDE.toFloat() / longest
            val scaled = Bitmap.createScaledBitmap(
                bitmap,
                max(1, (bitmap.width * scale).roundToInt()),
                max(1, (bitmap.height * scale).roundToInt()),
                true,
            )
            if (scaled !== bitmap) {
                bitmap.recycle()
                bitmap = scaled
            }
        }
        return bitmap
    }

    private fun Bitmap.toPixels(): Pixels {
        val argb = IntArray(width * height)
        getPixels(argb, 0, width, 0, 0, width, height)
        return Pixels(width, height, argb)
    }

    private companion object {
        const val TAG = "SignatureLoader"
        const val THUMB = 256
        const val MAX_SIDE = 512
    }
}
