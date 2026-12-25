package pl.przeor.photocleaner.processing

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import pl.przeor.photocleaner.analysis.FeatureExtractor
import pl.przeor.photocleaner.analysis.ImageFeatures
import pl.przeor.photocleaner.data.media.FolderScanner
import pl.przeor.photocleaner.data.media.ImageEntry
import pl.przeor.photocleaner.data.media.SystemTrash
import pl.przeor.photocleaner.di.DocumentKey
import pl.przeor.photocleaner.di.MediaWrites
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
    private val context: Context,
    private val scope: CoroutineScope,
    /** Runs before a scan reads any file; the app waits here for the start-up repairs of Geo and Timeline. */
    private val beforeScan: suspend () -> Unit = {},
) {
    private val _state = MutableStateFlow<ScanState>(ScanState.Idle)
    val state: StateFlow<ScanState> = _state.asStateFlow()

    private var job: Job? = null
    val isRunning: Boolean get() = job?.isActive == true

    fun start(treeUri: Uri, recursive: Boolean) {
        if (isRunning) return
        job = scope.launch {
            try {
                runScan(treeUri, recursive)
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

    private suspend fun runScan(treeUri: Uri, recursive: Boolean) {
        val startedAt = SystemClock.elapsedRealtime()
        _state.value = ScanState.Running(0, 0, 0, "Listing files…")
        beforeScan()

        // This block is blocking code, which a cancelled job does not interrupt by itself: the
        // scanner asks before each folder, each question and each wait whether to go on.
        val listing = withContext(Dispatchers.IO) {
            val listed = FolderScanner(context.contentResolver).listImages(treeUri, recursive) { ensureActive() }
            // Cancelled while the last folder was being listed: the question below is not asked.
            ensureActive()
            // Cross-check against MediaStore: files sitting in the system Trash
            // must never show up as duplicates, however the provider names them.
            val trashedPaths = SystemTrash.trashedImagePaths(context.contentResolver)
            FolderScanner.Listing(SystemTrash.withoutTrashed(listed.images, trashedPaths), listed.unreadableFolders)
        }
        val entries = listing.images

        val results = arrayOfNulls<ImageFeatures>(entries.size)
        val next = AtomicInteger()
        val done = AtomicInteger()
        val failed = AtomicInteger()
        _state.value = ScanState.Running(entries.size, 0, 0, entries.firstOrNull()?.name.orEmpty())

        val extractor = FeatureExtractor(context.contentResolver)
        coroutineScope {
            repeat(Runtime.getRuntime().availableProcessors().coerceIn(2, 6)) {
                launch(Dispatchers.Default) {
                    while (true) {
                        ensureActive()
                        val i = next.getAndIncrement()
                        val entry = entries.getOrNull(i) ?: break
                        results[i] = try {
                            // The Geo and Timeline parts may be writing to this very file.
                            MediaWrites.reading { extractor.extract(entry) }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (t: Throwable) { // includes OutOfMemoryError on odd files
                            null
                        }
                        if (results[i] == null) failed.incrementAndGet()
                        _state.value = ScanState.Running(entries.size, done.incrementAndGet(), failed.get(), entry.name)
                    }
                }
            }
        }

        _state.value = ScanState.Done(
            features = results.filterNotNull(),
            total = entries.size,
            failed = failed.get(),
            durationMs = SystemClock.elapsedRealtime() - startedAt,
            unreadableFolders = listing.unreadableFolders,
        )
    }
}

/**
 * The key ([ImageEntry.key]) a scan gives the file at the document address [document], through
 * whichever picked folder that address goes; null when it is not the address of a document.
 */
internal fun featureKeyOf(document: String): String? =
    DocumentKey.parts(document)?.let { ImageEntry.keyOf(it.authority, it.documentId) }
