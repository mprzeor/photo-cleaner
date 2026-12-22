package pl.przeor.photocleaner.processing

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import pl.przeor.photocleaner.analysis.FeatureExtractor
import pl.przeor.photocleaner.analysis.ImageFeatures
import pl.przeor.photocleaner.data.db.ImageFeatureDao
import pl.przeor.photocleaner.data.db.ImageFeatureEntity
import pl.przeor.photocleaner.data.media.FolderScanner
import pl.przeor.photocleaner.data.media.ImageEntry
import pl.przeor.photocleaner.data.media.SystemTrash
import pl.przeor.photocleaner.di.DocumentKey
import pl.przeor.photocleaner.di.MediaWrites
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger

sealed interface ScanState {
    data object Idle : ScanState

    data class Running(
        val total: Int,
        val done: Int,
        val cached: Int,
        val failed: Int,
        val currentName: String,
    ) : ScanState {
        val percent: Int get() = if (total == 0) 0 else done * 100 / total
    }

    data class Done(
        val features: List<ImageFeatures>,
        val total: Int,
        val cached: Int,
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
 * Flow: list files → look up cache by (key, size, lastModified) → extract features for
 * misses on N worker coroutines → write to Room in batches → publish [ScanState.Done]
 * with the feature list the results screen groups against.
 */
class ScanEngine(
    private val context: Context,
    private val dao: ImageFeatureDao,
    private val scope: CoroutineScope,
    /** Runs before a scan reads any file; the app waits here for the start-up repairs of Geo and Timeline. */
    private val beforeScan: suspend () -> Unit = {},
) {
    private val _state = MutableStateFlow<ScanState>(ScanState.Idle)
    val state: StateFlow<ScanState> = _state.asStateFlow()

    private var job: Job? = null
    val isRunning: Boolean get() = job?.isActive == true

    /** Held while a scan puts rows into the cache and while [forget] takes one out, so that neither happens half-way through the other. */
    private val cacheWrites = Mutex()

    /**
     * The files [forget] was called for since the scan now running began, by key. What that scan
     * read of them may be of the file as it was before, so none of it goes into the cache.
     * Only touched with [cacheWrites] held.
     */
    private val forgotten = HashSet<String>()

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

    /** Called after the user deletes photos: drop them from the current result and the cache. */
    suspend fun removeFeatures(keys: Set<String>) {
        if (keys.isEmpty()) return
        _state.update { s ->
            if (s is ScanState.Done) s.copy(features = s.features.filterNot { it.key in keys }) else s
        }
        keys.chunked(400).forEach { dao.deleteByKeys(it) }
    }

    /**
     * Called when another part of the app has written to the file at [document] and given it back
     * the modification time it had. The row kept for it is of the file as it was, and by size and
     * time – all a scan goes by – the two may no longer be told apart. Without the row the next
     * scan reads the file again.
     *
     * A scan that is running may have read the file before that write and not have put the row
     * down yet. So the file is also remembered until that scan ends, and what the scan has of it
     * is left out of the cache ([stillCurrent]) – also when it was read after the write, which
     * costs one more read the next time. The result on screen of that scan may show the file as
     * it was; the next scan does not.
     */
    suspend fun forget(document: Uri) {
        val key = cacheKeyOf(document.toString()) ?: return
        cacheWrites.withLock {
            forgotten += key
            dao.deleteByKeys(listOf(key))
        }
    }

    /** Puts [rows] of the scan now running into the cache, without those of files [forget] was called for meanwhile. */
    private suspend fun persist(rows: List<ImageFeatureEntity>) {
        cacheWrites.withLock {
            val current = stillCurrent(rows, forgotten)
            if (current.isNotEmpty()) dao.upsertAll(current)
        }
    }

    private suspend fun runScan(treeUri: Uri, recursive: Boolean) {
        val startedAt = SystemClock.elapsedRealtime()
        _state.value = ScanState.Running(0, 0, 0, 0, "Listing files…")
        // Whatever was written to before this point is read as it is now.
        cacheWrites.withLock { forgotten.clear() }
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

        // Cache lookup ---------------------------------------------------------------
        val known = remembered(entries, dao.getAll().associateBy { it.key })
        val results = known.results
        val toProcess = known.toProcess
        val cachedCount = known.cached

        val done = AtomicInteger(cachedCount)
        val failed = AtomicInteger(known.failed)
        fun publish(current: String) {
            _state.value = ScanState.Running(entries.size, done.get(), cachedCount, failed.get(), current)
        }
        publish(if (toProcess.isEmpty()) "" else entries[toProcess[0]].name)

        // Parallel extraction ----------------------------------------------------------
        if (toProcess.isNotEmpty()) {
            val extractor = FeatureExtractor(context.contentResolver)
            val workerCount = Runtime.getRuntime().availableProcessors().coerceIn(2, 6)

            val work = Channel<Int>(Channel.UNLIMITED).apply {
                toProcess.forEach { trySend(it) }
                close()
            }
            val toWrite = Channel<ImageFeatureEntity>(Channel.UNLIMITED)

            coroutineScope {
                val writer = launch(Dispatchers.IO) {
                    val batch = ArrayList<ImageFeatureEntity>(BATCH_SIZE)
                    for (item in toWrite) {
                        batch.add(item)
                        if (batch.size >= BATCH_SIZE) {
                            persist(batch)
                            batch.clear()
                        }
                    }
                    if (batch.isNotEmpty()) persist(batch)
                }

                coroutineScope {
                    repeat(workerCount) {
                        launch(Dispatchers.Default) {
                            for (i in work) {
                                val entry = entries[i]
                                val entity = try {
                                    // The Geo and Timeline parts may be writing to this very file.
                                    MediaWrites.reading { extractor.extract(entry) }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (t: Throwable) { // includes OutOfMemoryError on odd files
                                    null
                                } ?: ImageFeatureEntity.failed(entry)

                                if (entity.failed) failed.incrementAndGet()
                                results[i] = entity
                                toWrite.send(entity)
                                done.incrementAndGet()
                                publish(entry.name)
                            }
                        }
                    }
                }
                toWrite.close()
                writer.join()
            }
        }

        val features = results.filterNotNull().filterNot { it.failed }.map { it.toDomain() }
        _state.value = ScanState.Done(
            features = features,
            total = entries.size,
            cached = cachedCount,
            failed = failed.get(),
            durationMs = SystemClock.elapsedRealtime() - startedAt,
            unreadableFolders = listing.unreadableFolders,
        )
    }

    private companion object {
        const val BATCH_SIZE = 32
    }
}

/**
 * The key ([ImageEntry.key]) a scan gives the file at the document address [document], through
 * whichever picked folder that address goes; null when it is not the address of a document.
 */
internal fun cacheKeyOf(document: String): String? =
    DocumentKey.parts(document)?.let { ImageEntry.keyOf(it.authority, it.documentId) }

/**
 * [rows] a scan read, without those of the files in [forgotten] (by key): another part of the
 * app has written to them since the scan began, and the scan may have read them before that.
 */
internal fun stillCurrent(rows: List<ImageFeatureEntity>, forgotten: Set<String>): List<ImageFeatureEntity> =
    if (forgotten.isEmpty()) rows else rows.filterNot { it.key in forgotten }

/** What the cache already holds for the files a scan listed (see [remembered]). */
internal class Remembered(
    /** One slot per listed file: its row from the cache, or null when the file has to be read. */
    val results: Array<ImageFeatureEntity?>,
    /** The places of the files that have to be read. */
    val toProcess: List<Int>,
    /** How many files are taken from the cache. */
    val cached: Int,
    /** How many of those could not be decoded when they were read. */
    val failed: Int,
)

/**
 * Looks [entries] up in [cache] (by key). A row stands for a file as long as the file has the
 * size and modification time the row was made with. That goes for a file that could not be
 * decoded too: it is not tried again every scan, and it still counts as one that could not be
 * read – the scan that found it so is not the only one to say it.
 */
internal fun remembered(entries: List<ImageEntry>, cache: Map<String, ImageFeatureEntity>): Remembered {
    val results = arrayOfNulls<ImageFeatureEntity>(entries.size)
    val toProcess = ArrayList<Int>()
    var cached = 0
    var failed = 0
    entries.forEachIndexed { i, e ->
        val hit = cache[e.key]
        if (hit != null && hit.lastModified == e.lastModified && hit.size == e.size) {
            // Re-point to a URI that is valid for the current folder grant.
            results[i] = hit.copy(uri = e.uri.toString())
            cached++
            if (hit.failed) failed++
        } else {
            toProcess.add(i)
        }
    }
    return Remembered(results, toProcess, cached, failed)
}
