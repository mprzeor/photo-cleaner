package pl.przeor.photocleaner.geo.vision

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.media.ThumbnailUtils
import android.os.SystemClock
import android.util.Log
import android.util.Size
import pl.przeor.photocleaner.vision.Pixels
import pl.przeor.photocleaner.vision.SemanticEmbedder
import pl.przeor.photocleaner.vision.SignatureExtractor
import pl.przeor.photocleaner.vision.VisualSignature
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Produces the [VisualSignature] of a photo or video on Android. A small preview is enough:
 * the thumbnail a photo carries (or, without one, the photo decoded small), turned the right way,
 * or a frame of the video. The same preview
 * feeds the classic descriptors ([SignatureExtractor]) and, when available, the neural
 * [SemanticEmbedder]. Returns null for anything that cannot be previewed – the file then simply
 * takes no part in the visual matching.
 */
class SignatureLoader(private val embedder: SemanticEmbedder? = null) {

    /** Everything the diagnostics want to know about one file's analysis. */
    data class Loaded(
        val signature: VisualSignature?,
        /** How the preview was obtained (thumbnail, video frame); null when none could be. */
        val source: String?,
        val width: Int,
        val height: Int,
        val previewMillis: Long,
        val embedMillis: Long,
        val error: String?,
    ) {
        val embedded: Boolean get() = signature?.embedding != null
    }

    fun load(file: File, isVideo: Boolean): VisualSignature? = loadDetailed(file, isVideo).signature

    fun loadDetailed(file: File, isVideo: Boolean): Loaded {
        val started = SystemClock.elapsedRealtime()
        val preview = try {
            loadBitmap(file, isVideo)
        } catch (e: Exception) {
            Log.d(TAG, "No preview for $file: $e")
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
            Log.d(TAG, "Cannot analyse $file: $e")
            return Loaded(null, preview.second, bitmap.width, bitmap.height, previewMillis, 0, "${e.javaClass.simpleName}: ${e.message}")
        } finally {
            bitmap.recycle()
        }
    }

    /** The preview bitmap and a short description of where it came from. */
    private fun loadBitmap(file: File, isVideo: Boolean): Pair<Bitmap, String>? =
        if (isVideo) videoFrame(file)?.let { it to "video frame" } else ThumbnailUtils.createImageThumbnail(file, Size(THUMB, THUMB), null) to "thumbnail"

    /** A frame at 10 % of the clip – the same one the preview in the UI shows. */
    private fun videoFrame(file: File): Bitmap? {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.path)
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val timeUs = if (durationMs > 0) durationMs * 100L else 1_000_000L
            return retriever.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, THUMB, THUMB)
        } finally {
            retriever.release()
        }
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
