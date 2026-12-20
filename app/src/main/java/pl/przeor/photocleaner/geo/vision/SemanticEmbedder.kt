package pl.przeor.photocleaner.geo.vision

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.util.Log
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.imageembedder.ImageEmbedder
import kotlin.math.sqrt

/**
 * On-device image embeddings from MediaPipe's Image Embedder (MobileNet V3, ImageNet features).
 * Two pictures of the same kind of scene – a façade, a kitchen, a beach, people in the same
 * clothes – get vectors with a high cosine similarity even when their colours and framing differ,
 * which the classic descriptors of [SignatureExtractor] cannot tell.
 *
 * The model is bundled in the APK as [MODEL_ASSET]. When it cannot be loaded (missing asset,
 * unsupported ABI, old device) [open] returns null and the app silently falls back to the classic
 * descriptors only. One instance is used for a whole scan and must be [close]d afterwards.
 */
class SemanticEmbedder private constructor(private val embedder: ImageEmbedder) : AutoCloseable {

    private val lock = Any()

    /** L2-normalised embedding of an ARGB_8888 software bitmap, or null when inference fails. */
    fun embed(bitmap: Bitmap): FloatArray? {
        val image = BitmapImageBuilder(bitmap).build()
        try {
            // MediaPipe tasks are not documented as thread-safe; the scan runs several files in parallel.
            val result = synchronized(lock) { embedder.embed(image) }
            val vector = result.embeddingResult().embeddings().firstOrNull()?.floatEmbedding() ?: return null
            return normalise(vector)
        } catch (e: Exception) {
            Log.d(TAG, "Embedding failed: $e")
            return null
        } finally {
            image.close()
        }
    }

    override fun close() {
        try {
            embedder.close()
        } catch (e: Exception) {
            Log.d(TAG, "Closing the embedder failed: $e")
        }
    }

    companion object {
        private const val TAG = "SemanticEmbedder"

        /** MobileNet V3 (large) image embedder from the MediaPipe model zoo, float32, 224x224 input. */
        const val MODEL_ASSET = "models/mobilenet_v3_large.tflite"

        /**
         * MediaPipe 1.x needs Android 9. The manifest overrides that requirement so the app still
         * installs on Android 8, which makes this check the only thing keeping it from being
         * loaded there.
         */
        const val MIN_SDK = Build.VERSION_CODES.P

        /** Loads the model; throws when it cannot (used by the diagnostics to show the reason). */
        fun create(context: Context): SemanticEmbedder {
            if (Build.VERSION.SDK_INT < MIN_SDK) {
                throw UnsupportedOperationException("The neural model needs Android 9 or newer")
            }
            val options = ImageEmbedder.ImageEmbedderOptions.builder()
                .setBaseOptions(BaseOptions.builder().setModelAssetPath(MODEL_ASSET).build())
                .setRunningMode(RunningMode.IMAGE)
                .setL2Normalize(true)
                .setQuantize(false)
                .build()
            return SemanticEmbedder(ImageEmbedder.createFromOptions(context, options))
        }

        fun open(context: Context): SemanticEmbedder? = try {
            create(context)
        } catch (e: Exception) {
            Log.w(TAG, "Image embedder unavailable, using classic descriptors only: $e")
            null
        } catch (e: LinkageError) {
            Log.w(TAG, "Image embedder native library unavailable, using classic descriptors only: $e")
            null
        }

        internal fun normalise(vector: FloatArray): FloatArray {
            var sum = 0f
            for (v in vector) sum += v * v
            val norm = sqrt(sum)
            if (norm <= 0f || norm.isNaN()) return vector
            return FloatArray(vector.size) { vector[it] / norm }
        }
    }
}
