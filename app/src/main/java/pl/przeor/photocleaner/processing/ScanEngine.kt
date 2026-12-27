package pl.przeor.photocleaner.processing

import android.content.Context
import android.os.SystemClock
import pl.przeor.photocleaner.analysis.FeatureExtractor
import pl.przeor.photocleaner.analysis.ImageFeatures
import pl.przeor.photocleaner.files.MediaTypes
import pl.przeor.photocleaner.files.PhoneFolder
import pl.przeor.photocleaner.vision.SemanticEmbedder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

sealed interface ScanState {
    data object Idle : ScanState

    data class Running(
        val total: Int,
        val done: Int,
        val failed: Int,
    ) : ScanState

    data class Done(
        val features: List<ImageFeatures>,
        val total: Int,
        val failed: Int,
        val durationMs: Long,
        /** Subfolders that could not be listed: their photos are in no part of this result. */
        val unreadableFolders: Int = 0,
        /** Paths of the photos moved to the Trash since the scan; [features] still has them. */
        val trashed: Set<String> = emptySet(),
    ) : ScanState

    data class Error(val message: String) : ScanState
}

/**
 * The scan of Duplicates, for as long as its screens are open ([scope]).
 *
 * Lists the photos, reads the features of every one of them on several worker coroutines and
 * publishes [ScanState.Done] with the list the results screen groups. Nothing is kept between
 * scans: each one reads all photos.
 */
class ScanEngine(private val scope: CoroutineScope, private val context: Context) {
    private val _state = MutableStateFlow<ScanState>(ScanState.Idle)
    val state: StateFlow<ScanState> = _state.asStateFlow()

    private var job: Job? = null

    fun start(folder: File, recursive: Boolean) {
        if (job?.isActive == true) return
        job = scope.launch {
            try {
                runScan(folder, recursive)
            } catch (e: CancellationException) {
                _state.value = ScanState.Idle
                throw e
            } catch (t: Throwable) {
                _state.value = ScanState.Error(t.message ?: t.javaClass.simpleName)
            }
        }
    }

    fun cancel() {
        job?.cancel()
    }

    /** Marks a photo of the current result as moved to the Trash. */
    fun remove(key: String) = _state.update { s ->
        if (s is ScanState.Done) s.copy(trashed = s.trashed + key) else s
    }

    private suspend fun runScan(folder: File, recursive: Boolean) {
        val startedAt = SystemClock.elapsedRealtime()
        _state.value = ScanState.Running(0, 0, 0)

        val listing = withContext(Dispatchers.IO) { PhoneFolder.list(folder, recursive) { ensureActive() } }
        val photos = listing.files.map { it.file }.filter { MediaTypes.isImage(it.name) }

        val results = arrayOfNulls<ImageFeatures>(photos.size)
        val next = AtomicInteger()
        val done = AtomicInteger()
        val failed = AtomicInteger()
        _state.value = ScanState.Running(photos.size, 0, 0)

        var embedder: SemanticEmbedder? = null
        try {
            // Set in there: a scan cancelled meanwhile gets no result back, and the model would stay open.
            withContext(Dispatchers.IO) { embedder = SemanticEmbedder.open(context) }
            val extractor = FeatureExtractor(embedder)
            coroutineScope {
                repeat(Runtime.getRuntime().availableProcessors().coerceIn(2, 6)) {
                    launch(Dispatchers.Default) {
                        while (true) {
                            ensureActive()
                            val i = next.getAndIncrement()
                            val photo = photos.getOrNull(i) ?: break
                            results[i] = try {
                                extractor.extract(photo)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (t: Throwable) { // includes OutOfMemoryError on odd files
                                null
                            }
                            if (results[i] == null) failed.incrementAndGet()
                            synchronized(done) { _state.value = ScanState.Running(photos.size, done.incrementAndGet(), failed.get()) }
                        }
                    }
                }
            }
        } finally {
            embedder?.close()
        }

        _state.value = ScanState.Done(
            features = results.filterNotNull(),
            total = photos.size,
            failed = failed.get(),
            durationMs = SystemClock.elapsedRealtime() - startedAt,
            unreadableFolders = listing.unreadable,
        )
    }
}
