package pl.przeor.photocleaner.processing

import android.os.SystemClock
import pl.przeor.photocleaner.analysis.FeatureExtractor
import pl.przeor.photocleaner.analysis.ImageFeatures
import pl.przeor.photocleaner.di.MediaWrites
import pl.przeor.photocleaner.files.MediaTypes
import pl.przeor.photocleaner.files.PhoneFolder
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
        val currentName: String,
    ) : ScanState {
        val percent: Int get() = if (total == 0) 0 else done * 100 / total
    }

    data class Done(
        val features: List<ImageFeatures>,
        val total: Int,
        val failed: Int,
        val durationMs: Long,
        /** Subfolders that could not be listed: their photos are in no part of this result. */
        val unreadableFolders: Int = 0,
    ) : ScanState

    data class Error(val message: String) : ScanState
}

/**
 * Application-scoped so a scan keeps running while the user navigates between screens.
 *
 * Lists the photos, reads the features of every one of them on several worker coroutines and
 * publishes [ScanState.Done] with the list the results screen groups. Nothing is kept between
 * scans: each one reads all photos.
 */
class ScanEngine(
    private val scope: CoroutineScope,
    /** Runs before a scan reads any file; the app waits here for the start-up repairs of Geo and Timeline. */
    private val beforeScan: suspend () -> Unit = {},
) {
    private val _state = MutableStateFlow<ScanState>(ScanState.Idle)
    val state: StateFlow<ScanState> = _state.asStateFlow()

    private var job: Job? = null
    val isRunning: Boolean get() = job?.isActive == true

    fun start(folder: File, recursive: Boolean) {
        if (isRunning) return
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

    fun reset() {
        if (!isRunning) _state.value = ScanState.Idle
    }

    /** Takes photos out of the current result: moved to the Trash, or renamed by Timeline. */
    fun removeFeatures(keys: Set<String>) = _state.update { s ->
        if (s is ScanState.Done) s.copy(features = s.features.filterNot { it.key in keys }) else s
    }

    private suspend fun runScan(folder: File, recursive: Boolean) {
        val startedAt = SystemClock.elapsedRealtime()
        _state.value = ScanState.Running(0, 0, 0, "Listing files…")
        beforeScan()

        val listing = withContext(Dispatchers.IO) { PhoneFolder.list(folder, recursive) { ensureActive() } }
        val photos = listing.files.map { it.file }.filter { MediaTypes.isImage(it.name) }

        val results = arrayOfNulls<ImageFeatures>(photos.size)
        val next = AtomicInteger()
        val done = AtomicInteger()
        val failed = AtomicInteger()
        _state.value = ScanState.Running(photos.size, 0, 0, photos.firstOrNull()?.name.orEmpty())

        val extractor = FeatureExtractor()
        coroutineScope {
            repeat(Runtime.getRuntime().availableProcessors().coerceIn(2, 6)) {
                launch(Dispatchers.Default) {
                    while (true) {
                        ensureActive()
                        val i = next.getAndIncrement()
                        val photo = photos.getOrNull(i) ?: break
                        results[i] = try {
                            // The Geo and Timeline parts may be writing to this very file.
                            MediaWrites.reading { extractor.extract(photo) }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (t: Throwable) { // includes OutOfMemoryError on odd files
                            null
                        }
                        if (results[i] == null) failed.incrementAndGet()
                        _state.value = ScanState.Running(photos.size, done.incrementAndGet(), failed.get(), photo.name)
                    }
                }
            }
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
