package pl.przeor.photocleaner.geo.scan

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import pl.przeor.photocleaner.geo.io.SafOps
import pl.przeor.photocleaner.geo.vision.SemanticEmbedder
import pl.przeor.photocleaner.geo.vision.SignatureLoader
import pl.przeor.photocleaner.geo.vision.VisualSimilarity
import java.util.Locale

/**
 * Analyses a handful of files from the folder exactly like the scan does and reports what happened:
 * whether the neural model loads, how each preview was obtained, and the raw similarity numbers of
 * every pair. The report is meant to be copied out of the app to calibrate the thresholds.
 */
class VisualDiagnostics(private val context: Context) {

    suspend fun run(treeUri: Uri): String = withContext(Dispatchers.IO) {
        val media = SafOps.listTree(context.contentResolver, treeUri) { ensureActive() }.files
            .filter { MediaTypes.isMedia(it.item.name, it.item.mime) }
            .sortedWith(compareBy({ it.folder.lowercase(Locale.ROOT) }, { it.item.name.lowercase(Locale.ROOT) }))
        val samples = media.filter { !MediaTypes.isVideo(it.item.name, it.item.mime) }.take(PHOTO_SAMPLES) +
            media.filter { MediaTypes.isVideo(it.item.name, it.item.mime) }.take(VIDEO_SAMPLES)

        buildString {
            appendLine("${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ${Build.SUPPORTED_ABIS.joinToString()}")
            appendLine("Model: ${SemanticEmbedder.MODEL_ASSET} – ${modelAssetStatus()}")

            var embedder: SemanticEmbedder? = null
            val loadStarted = SystemClock.elapsedRealtime()
            try {
                embedder = SemanticEmbedder.create(context)
                appendLine("MediaPipe embedder: loaded in ${SystemClock.elapsedRealtime() - loadStarted} ms")
            } catch (e: Exception) {
                appendLine("MediaPipe embedder: ERROR ${e.javaClass.simpleName}: ${e.message}")
            } catch (e: LinkageError) {
                appendLine("MediaPipe embedder: native library ERROR ${e.javaClass.simpleName}: ${e.message}")
            }
            appendLine("Folder with subfolders: ${media.size} media files; sample: ${samples.size}")

            try {
                val loader = SignatureLoader(context, embedder)
                val loaded = samples.map { found ->
                    val child = found.item
                    found.path { it.name } to loader.loadDetailed(child.uri, MediaTypes.isVideo(child.name, child.mime))
                }
                for ((path, result) in loaded) {
                    appendLine()
                    appendLine("$path: ${describe(result)}")
                }
                val withSignature = loaded.filter { it.second.signature != null }
                if (withSignature.size >= 2) {
                    appendLine()
                    appendLine(
                        "Pair similarity – cos: raw cosine of the embeddings; model: cos rescaled " +
                            "(${fmt(VisualSimilarity.COSINE_FLOOR)} → 0, ${fmt(VisualSimilarity.COSINE_CEILING)} → 1); " +
                            "classic: colors/layout/edges; total: the score shown in the list. Weak below ${fmt(VisualSimilarity.THRESHOLD)}.",
                    )
                    for (i in withSignature.indices) {
                        for (j in i + 1 until withSignature.size) {
                            val a = withSignature[i].second.signature!!
                            val b = withSignature[j].second.signature!!
                            val parts = VisualSimilarity.compare(a, b)
                            val ea = a.embedding
                            val eb = b.embedding
                            val cosine = if (ea != null && eb != null && ea.size == eb.size) VisualSimilarity.cosine(ea, eb) else null
                            append("  ${shorten(withSignature[i].first)} ↔ ${shorten(withSignature[j].first)}: ")
                            if (cosine != null) append("cos ${fmt(cosine)}  model ${fmt(parts.semantic ?: 0f)}  ")
                            appendLine("classic ${fmt(parts.classic)}  total ${fmt(parts.score)}")
                        }
                    }
                }
            } finally {
                embedder?.close()
            }
        }.trimEnd()
    }

    private fun modelAssetStatus(): String = try {
        context.assets.openFd(SemanticEmbedder.MODEL_ASSET).use { "present, ${String.format(Locale.US, "%.1f", it.length / 1_048_576.0)} MB, uncompressed" }
    } catch (e: Exception) {
        try {
            context.assets.open(SemanticEmbedder.MODEL_ASSET).use { "present, but compressed in the APK (${e.javaClass.simpleName})" }
        } catch (e2: Exception) {
            "MISSING from the APK (${e2.javaClass.simpleName})"
        }
    }

    private fun describe(result: SignatureLoader.Loaded): String {
        if (result.signature == null) return "NO signature – ${result.error ?: "unknown reason"}" + (result.source?.let { " (preview: $it)" } ?: "")
        return buildString {
            append("preview ${result.source} ${result.width}×${result.height} in ${result.previewMillis} ms; classic descriptors OK; ")
            val embedding = result.signature.embedding
            if (embedding != null) append("embedding of ${embedding.size} values in ${result.embedMillis} ms")
            else append("no embedding" + (result.error?.let { " ($it)" } ?: ""))
        }
    }

    /** The file name of a path, cut in the middle when long. */
    private fun shorten(path: String): String {
        val name = path.substringAfterLast('/')
        return if (name.length <= 18) name else name.take(8) + "…" + name.takeLast(9)
    }

    private fun fmt(value: Float): String = String.format(Locale.US, "%.2f", value)

    private companion object {
        const val PHOTO_SAMPLES = 6
        const val VIDEO_SAMPLES = 2
    }
}
