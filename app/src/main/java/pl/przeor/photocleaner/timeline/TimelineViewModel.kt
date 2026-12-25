package pl.przeor.photocleaner.timeline

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import coil3.SingletonImageLoader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import pl.przeor.photocleaner.PhotoCleanerApp
import pl.przeor.photocleaner.R
import pl.przeor.photocleaner.di.MediaWrites
import pl.przeor.photocleaner.processing.cacheKeyOf
import pl.przeor.photocleaner.timeline.io.FileTimes
import pl.przeor.photocleaner.timeline.io.ReplaceJournal
import pl.przeor.photocleaner.timeline.io.SafOps
import pl.przeor.photocleaner.timeline.meta.DateWriter
import pl.przeor.photocleaner.timeline.meta.FileChangedException
import pl.przeor.photocleaner.timeline.meta.MetadataReader
import pl.przeor.photocleaner.timeline.meta.Parsers
import pl.przeor.photocleaner.timeline.model.MediaItem
import pl.przeor.photocleaner.timeline.model.ZoneResolver
import pl.przeor.photocleaner.timeline.model.ZoneSource
import pl.przeor.photocleaner.timeline.scan.FolderScanner
import pl.przeor.photocleaner.timeline.scan.ScanCacheStore
import pl.przeor.photocleaner.timeline.scan.toCache
import pl.przeor.photocleaner.timeline.scan.toItem
import pl.przeor.photocleaner.timeline.ui.leavesDateAsItIs
import pl.przeor.photocleaner.timeline.ui.zoneForNameDate
import java.io.File
import java.time.ZoneId

class TimelineViewModel(application: Application) : AndroidViewModel(application) {
    private val prefs = application.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val scanner = FolderScanner(application)
    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()
    private val _messages = Channel<UiMessage>(Channel.BUFFERED)
    /** One-off messages for the snackbar. */
    val messages: Flow<UiMessage> = _messages.receiveAsFlow()
    private var scanJob: Job? = null

    /** The time zone the device was set to when the dates of the listed files were read (see `CachedFile.dateReadInDeviceZone`). */
    private var itemsZone: ZoneId = ZoneId.systemDefault()

    /**
     * The last date change, kept so it can be taken back: [item] is the file right after the
     * change, [previous] the file as the list showed it before. An undo also restores the
     * modification time the file had right before the write ([modifiedBefore]), which is not
     * always the one [previous] remembers from the scan.
     */
    private class UndoRecord(val token: Long, val item: MediaItem, val undo: DateWriter.Undo, val previous: MediaItem, val modifiedBefore: Long)

    private var lastUndo: UndoRecord? = null
    private var undoCounter = 0L
    /** Private copies of originals that were replaced as a whole; only the latest change keeps one. */
    private val undoDir: File get() = File(getApplication<Application>().noBackupFilesDir, UNDO_DIR)

    private val app: Application get() = getApplication()

    /**
     * What the scans learned about each folder, kept between runs. It is tied to the installed
     * build (its install time): another build may read the metadata differently.
     */
    private val scanCache by lazy {
        val installed = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).lastUpdateTime }.getOrDefault(0L)
        ScanCacheStore(File(app.noBackupFilesDir, CACHE_DIR), installed)
    }
    private val cacheWrites = Mutex()
    private var cacheVersion = 0L
    /** Files whose date was changed while a scan was running; the scan may have read them before the change. */
    private val changedDuringScan = HashMap<String, MediaItem>()

    init {
        refreshFileTimeAccess()
        val restored = restoreFolder()
        viewModelScope.launch {
            withContext(Dispatchers.IO) { undoDir.deleteRecursively() } // undo does not survive a restart
            // A save cut short by the app being killed is completed when the app starts, before the
            // files are read again (see StartupRecovery). This waits for that and reports what it did.
            val recovered = (app as PhotoCleanerApp).container.startupRecovery.timelineRecovered()
            if (recovered.isNotEmpty()) send(recovered.joinToString("\n") { recoveryMessage(it) })
            if (restored) rescan()
        }
    }

    private fun recoveryMessage(recovered: ReplaceJournal.Recovered): String = when (recovered.state) {
        ReplaceJournal.Recovered.State.FINISHED -> app.getString(R.string.recovered_finished, recovered.name)
        ReplaceJournal.Recovered.State.PENDING -> app.getString(R.string.recovered_pending, recovered.name)
        ReplaceJournal.Recovered.State.RESCUED -> app.getString(R.string.recovered_rescued, recovered.name, recovered.detail.orEmpty())
        ReplaceJournal.Recovered.State.SALVAGED -> app.getString(R.string.recovered_salvaged, recovered.name, recovered.detail.orEmpty())
        ReplaceJournal.Recovered.State.REPLACED -> app.getString(R.string.recovered_replaced, recovered.name, recovered.detail.orEmpty())
        ReplaceJournal.Recovered.State.REVERTED -> app.getString(R.string.recovered_reverted, recovered.name)
        ReplaceJournal.Recovered.State.CHANGED -> app.getString(R.string.recovered_changed, recovered.name)
        ReplaceJournal.Recovered.State.DAMAGED -> app.getString(R.string.recovered_damaged)
    }

    /** Re-reads the "all files access" permission (call when the app comes back to the foreground). */
    fun refreshFileTimeAccess() {
        val granted = FileTimes.hasAccess(app)
        _state.update { if (it.fileTimeAccess == granted) it else it.copy(fileTimeAccess = granted) }
    }

    /** Shows the folder picked last time; false when there is none (any more). The caller starts the scan. */
    private fun restoreFolder(): Boolean {
        val saved = prefs.getString(KEY_FOLDER, null) ?: return false
        val uri = Uri.parse(saved)
        val granted = app.contentResolver.persistedUriPermissions.any {
            it.uri == uri && it.isReadPermission && it.isWritePermission
        }
        if (!granted) {
            prefs.edit().remove(KEY_FOLDER).apply()
            return false
        }
        _state.update { it.copy(folderUri = uri, folderName = SafOps.displayName(uri)) }
        return true
    }

    fun openFolder(uri: Uri) {
        // A change or an undo that is under way belongs to the folder on screen: its result goes
        // into that list, and the undo is still reading the copy of the original that forgetting
        // it below would delete. The menu does not offer the change meanwhile; this is for a
        // picker that was already open.
        if (_state.value.saving) {
            send(app.getString(R.string.folder_change_while_saving))
            return
        }
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching { app.contentResolver.takePersistableUriPermission(uri, flags) }
            .onFailure { Log.w(TAG, "Cannot persist permission for $uri", it) }
        prefs.edit().putString(KEY_FOLDER, uri.toString()).apply()
        forgetUndo()
        _state.update {
            it.withItems(emptyList())
                .copy(folderUri = uri, folderName = SafOps.displayName(uri), error = null, pending = null, unreadableFolders = 0)
        }
        rescan()
    }

    /**
     * Lists the folder and reads the files that are new or have changed since they were last read;
     * the rest comes from what is already known (the list on screen, or the cache from an earlier
     * run, which is shown right away). With [useCache] false every file is read again.
     */
    fun rescan(useCache: Boolean = true) {
        val uri = _state.value.folderUri ?: return
        scanJob?.cancel()
        scanJob = viewModelScope.launch {
            changedDuringScan.clear()
            _state.update { it.copy(scan = ScanProgress(FolderScanner.Phase.LISTING, 0, 0), error = null) }
            try {
                // Not before the start-up repairs are done, whichever way the scan was started.
                (app as PhotoCleanerApp).container.startupRecovery.await()
                // A date the file gives without a zone was read as local time of the zone the device
                // was in then. Once the device is elsewhere it is another moment: read again.
                val zone = ZoneId.systemDefault()
                val shown = _state.value.items
                var known = if (useCache) shown.toCache().filter { itemsZone == zone || !it.dateReadInDeviceZone } else emptyList()
                if (useCache && shown.isEmpty()) {
                    val remembered = withContext(Dispatchers.IO) {
                        runCatching { scanCache.load(uri.toString(), zone.id) }
                            .onFailure { Log.w(TAG, "Cannot read the scan cache", it) }
                            .getOrNull()
                            ?.let { files -> files to files.map { it.toItem(uri) } }
                    }
                    if (remembered != null && remembered.first.isNotEmpty()) {
                        known = remembered.first
                        itemsZone = zone
                        _state.update { it.withItems(remembered.second) }
                    }
                }
                val job = coroutineContext.job
                val scanned = scanner.scan(uri, known.associateBy { it.documentId }) { phase, done, total ->
                    // Called from the scanner's worker threads. A scan that was cancelled (another
                    // folder was opened) must not put its progress over the scan that replaced it:
                    // nobody would take it down again, and the refresh actions would stay disabled.
                    _state.update { if (job.isActive) it.copy(scan = ScanProgress(phase, done, total)) else it }
                }
                val items = scanned.items.map { changedDuringScan[it.key] ?: it }
                changedDuringScan.clear()
                itemsZone = zone
                // The confirmation dialog may be open on a file that was shown from memory while
                // this scan ran, and that the scan did not find again or found with another date.
                var dropped: Pair<PendingChange, StalePending>? = null
                _state.update {
                    val stale = it.pending.staleIn(items, it.saving)
                    dropped = it.pending?.let { pending -> stale?.let { why -> pending to why } }
                    it.withItems(items)
                        .copy(scan = null, unreadableFolders = scanned.unreadableFolders, pending = if (stale == null) it.pending else null)
                }
                dropped?.let { (pending, why) -> send(staleMessage(pending, why)) }
                saveCache(uri, items)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Scan failed", e)
                _state.update { it.copy(scan = null, error = app.getString(R.string.scan_failed, e.message ?: e.javaClass.simpleName)) }
            }
        }
    }

    fun toggleUndatedFilter() = _state.update { it.copy(showOnlyUndated = !it.showOnlyUndated) }

    fun toggleOrder() = _state.update { it.copy(newestFirst = !it.newestFirst) }

    /** Called when a thumbnail has been dropped on the timeline; opens the confirmation dialog. */
    fun requestDateChange(key: String, newTime: Long, zone: ZoneId, zoneSource: ZoneSource) {
        val state = _state.value
        val item = state.items.firstOrNull { it.key == key } ?: return
        val wholeSeconds = Math.floorDiv(newTime, 1000L) * 1000L
        if (leavesDateAsItIs(item.takenAt, state.zones.zoneOf(key).zone, wholeSeconds, zone)) {
            send(app.getString(R.string.date_unchanged))
            return
        }
        _state.update {
            it.copy(pending = PendingChange(item, wholeSeconds, zone, zoneSource, DateWriter.support(item), currentZone = it.zones.zoneOf(key)))
        }
    }

    /**
     * Long-press-and-release on a file without a metadata date: proposes the timestamp embedded in
     * its file name, read as local time in [zone] (the zone of the nearest file on the timeline).
     */
    fun requestNameDate(key: String, zone: ZoneId, zoneSource: ZoneSource) {
        val item = _state.value.items.firstOrNull { it.key == key } ?: return
        if (item.hasMetadataDate) return
        val local = Parsers.localDateTimeFromFileName(item.name)
        if (local == null) {
            send(app.getString(R.string.name_date_missing))
            return
        }
        val newTime = local.atZone(zone).toInstant().toEpochMilli()
        _state.update {
            it.copy(
                pending = PendingChange(
                    item, newTime, zone, zoneSource, DateWriter.support(item),
                    currentZone = it.zones.zoneOf(key), fromFileName = true,
                ),
            )
        }
    }

    fun showDetails(key: String) = _state.update { it.copy(detailsKey = key) }

    fun closeDetails() = _state.update { it.copy(detailsKey = null) }

    /** From the details dialog: propose the file-name date, in the zone of the file nearest in time. */
    fun requestNameDateFromDetails(key: String) {
        val state = _state.value
        val item = state.items.firstOrNull { it.key == key } ?: return
        // The same zone as when the file is long-pressed on the timeline.
        val info = zoneForNameDate(state.zones, item.timelineTime)
        _state.update { it.copy(detailsKey = null) }
        requestNameDate(key, info.zone, info.source)
    }

    fun cancelDateChange() {
        if (!_state.value.saving) _state.update { it.copy(pending = null) }
    }

    /** Writes [finalTime] (the proposed time, possibly with adjusted minutes) in the pending change's zone. */
    fun confirmDateChange(finalTime: Long, zone: ZoneId) {
        val current = _state.value
        val pending = current.pending ?: return
        val treeUri = current.folderUri ?: return
        if (current.saving) return
        // Asked again here, where the write starts: only a file that is listed now, and as the
        // dialog shows it, is written to.
        pending.staleIn(current.items, saving = false)?.let { why ->
            _state.update { it.copy(pending = null) }
            send(staleMessage(pending, why))
            return
        }
        val wholeSeconds = Math.floorDiv(finalTime, 1000L) * 1000L
        val token = ++undoCounter
        val backup = File(undoDir, "$token.orig")
        viewModelScope.launch {
            _state.update { it.copy(saving = true) }
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    undoDir.mkdirs()
                    val outcome = DateWriter.write(app, pending.item, wholeSeconds, zone, backup)
                    // The date is in the file from here on. Failing to read the file again must not turn
                    // that into a failed change: the user would be told so and lose the way to undo it.
                    val updated = try {
                        scanner.reload(treeUri, pending.item)
                    } catch (e: Exception) {
                        Log.w(TAG, "Cannot read ${pending.item.name} again after the change", e)
                        pending.item.withWrittenDate(wholeSeconds, zone, outcome.zoneInFile)
                    }
                    outcome to updated
                }
            }
            result.fold(
                onSuccess = { (outcome, updated) ->
                    forgetUndo()
                    lastUndo = UndoRecord(token, updated, outcome.undo, pending.item, outcome.modifiedBefore)
                    _state.update { s ->
                        s.withItems(s.items.map { if (it.key == updated.key) updated else it })
                            .copy(pending = null, saving = false, undoName = updated.name)
                    }
                    remember(treeUri, updated)
                    val message = when (outcome.fileTime) {
                        FileTimes.Result.UPDATED -> app.getString(R.string.date_changed_with_file_time, updated.name)
                        FileTimes.Result.NO_PERMISSION -> app.getString(R.string.date_changed_no_file_time, updated.name)
                        FileTimes.Result.UNSUPPORTED_LOCATION -> app.getString(R.string.date_changed, updated.name)
                        FileTimes.Result.FAILED -> app.getString(R.string.date_changed_file_time_failed, updated.name)
                    }
                    send(if (outcome.zoneStored) message else app.getString(R.string.date_changed_zone_not_stored, message), undoToken = token)
                },
                onFailure = { e ->
                    Log.e(TAG, "Date change failed for ${pending.item.name}", e)
                    backup.delete()
                    // The file turned out not to hold the date the list shows for it: show what it
                    // holds, so that the user sees what a change would replace before asking again.
                    val seen = if (e is DateWriter.UnseenDateException) {
                        withContext(Dispatchers.IO) { runCatching { scanner.reload(treeUri, pending.item) }.getOrNull() }
                    } else {
                        null
                    }
                    _state.update { s ->
                        val shown = if (seen != null) s.withItems(s.items.map { if (it.key == seen.key) seen else it }) else s
                        shown.copy(pending = null, saving = false)
                    }
                    if (seen != null) remember(treeUri, seen)
                    val reason = e.message ?: e.javaClass.simpleName
                    send(app.getString(if (seen != null) R.string.date_change_failed_date_shown else R.string.date_change_failed, reason))
                },
            )
        }
    }

    /**
     * Takes back the last date change: the file gets back exactly the bytes it had before, and the
     * modification time it had right before the change – or the user is told that this one could
     * not be put back. With a [token] only the change that token belongs to is undone (the
     * snackbar action of an older change does nothing once a newer change exists).
     */
    fun undoLastChange(token: Long? = null) {
        val record = lastUndo ?: return
        if (token != null && token != record.token) return
        val current = _state.value
        val treeUri = current.folderUri ?: return
        if (current.saving) return
        viewModelScope.launch {
            _state.update { it.copy(saving = true, undoName = null) }
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    // Refuses (FileChangedException) unless the file still holds what the change left in it.
                    val fileTime = DateWriter.revert(app, record.item, record.undo, record.modifiedBefore)
                    // The file is back as it was from here on, whether or not it can be read again right now.
                    val restored = try {
                        scanner.reload(treeUri, record.item)
                    } catch (e: Exception) {
                        Log.w(TAG, "Cannot read ${record.item.name} again after the undo", e)
                        record.previous
                    }
                    fileTime to restored
                }
            }
            result.fold(
                onSuccess = { (fileTime, restored) ->
                    forgetUndo()
                    _state.update { s ->
                        s.withItems(s.items.map { if (it.key == restored.key) restored else it }).copy(saving = false)
                    }
                    remember(treeUri, restored)
                    send(app.getString(undoneMessage(fileTime), restored.name))
                },
                onFailure = { e ->
                    Log.e(TAG, "Undo failed for ${record.item.name}", e)
                    // A failure before anything was written – the storage is out, an earlier
                    // unfinished write is in the way – leaves the undo, and the copy of the
                    // original it needs, for another try.
                    if (record.undo.stillPossibleAfter(e)) {
                        _state.update { it.copy(saving = false, undoName = record.item.name) }
                    } else {
                        forgetUndo()
                        _state.update { it.copy(saving = false) }
                    }
                    send(
                        if (e is FileChangedException) {
                            app.getString(R.string.undo_file_changed, record.item.name)
                        } else {
                            app.getString(R.string.undo_failed, e.message ?: e.javaClass.simpleName)
                        },
                    )
                },
            )
        }
    }

    /**
     * Gives [item] the name [newName], made of its capture date (see [MediaItem.cameraName]);
     * refused when the folder has a file of that name. Not while the folder is being read: that
     * scan may have listed the file by its old name.
     */
    fun rename(item: MediaItem, newName: String) {
        val current = _state.value
        val treeUri = current.folderUri ?: return
        if (current.saving || current.scan != null) return
        viewModelScope.launch {
            _state.update { it.copy(saving = true, detailsKey = null) }
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val renamed = MediaWrites.exclusive {
                        PendingWrites.finish(app, item.uri) // what is unfinished would not be found under the new name
                        // The list may be behind the file, and the name is made of the date in it.
                        val fresh = MetadataReader.readMetadata(app, item.uri, item.name, item.mime, item.isVideo)
                        DateWriter.refusal(item, fresh)?.let { throw it }
                        SafOps.rename(app.contentResolver, treeUri, item.uri, item.name, newName)
                    }
                    // Neither name may stand in the results of Duplicates for the file that had it before.
                    val keys = setOfNotNull(cacheKeyOf(item.uri.toString()), cacheKeyOf(renamed.uri.toString()))
                    (app as PhotoCleanerApp).container.scanEngine.removeFeatures(keys)
                    scanner.reload(treeUri, item.copy(uri = renamed.uri, documentId = renamed.documentId, name = renamed.name))
                }
            }
            _state.update { it.copy(saving = false) }
            result.fold(
                onSuccess = { renamed ->
                    // An undo would not find this file under its old name, or take it for the one that had the new name before.
                    if (lastUndo?.item?.key in listOf(item.key, renamed.key)) forgetUndo()
                    SingletonImageLoader.get(app).memoryCache?.clear() // nor may that one's preview be shown for it
                    // The list may still have a deleted file of the new name: never two of one key.
                    _state.update { s -> s.withItems(s.items.filter { it.key != renamed.key }.map { if (it.key == item.key) renamed else it }) }
                    saveCache(treeUri, _state.value.items)
                    send(app.getString(R.string.renamed, renamed.name))
                },
                onFailure = { e ->
                    Log.e(TAG, "Renaming ${item.name} failed", e)
                    send(app.getString(R.string.rename_failed, item.name, e.message ?: e.javaClass.simpleName))
                    rescan() // the folder may not be as the list shows it
                },
            )
        }
    }

    /** Keeps the cache (and a scan that is running) in step with a file this app has just rewritten. */
    private fun remember(treeUri: Uri, changed: MediaItem) {
        val current = _state.value
        if (current.folderUri != treeUri) return
        if (scanJob?.isActive == true) changedDuringScan[changed.key] = changed
        saveCache(treeUri, current.items)
    }

    /** Stores [items] as the cache of [treeUri]; of several lists waiting to be written only the newest is. */
    private fun saveCache(treeUri: Uri, items: List<MediaItem>) {
        val version = ++cacheVersion
        val zone = itemsZone.id
        viewModelScope.launch {
            cacheWrites.withLock {
                if (version != cacheVersion) return@withLock
                withContext(Dispatchers.IO) {
                    runCatching { scanCache.save(treeUri.toString(), items.toCache(), zone) }
                        .onFailure { Log.w(TAG, "Cannot save the scan cache", it) }
                }
            }
        }
    }

    /** Drops the pending undo (and the copy of the original it may hold). */
    private fun forgetUndo() {
        (lastUndo?.undo as? DateWriter.Undo.Original)?.file?.delete()
        lastUndo = null
        _state.update { if (it.undoName == null) it else it.copy(undoName = null) }
    }

    private fun staleMessage(pending: PendingChange, why: StalePending): String = app.getString(
        when (why) {
            StalePending.NOT_LISTED -> R.string.pending_file_not_listed
            StalePending.CHANGED -> R.string.pending_file_changed
        },
        pending.item.name,
    )

    /** Replaces the item list and recomputes the zone every item is displayed in. */
    private fun UiState.withItems(newItems: List<MediaItem>): UiState =
        copy(items = newItems, zones = ZoneResolver.forItems(newItems, ZoneId.systemDefault()))

    private fun send(message: String, undoToken: Long? = null) {
        _messages.trySend(UiMessage(message, undoToken))
    }

    private companion object {
        const val TAG = "TimelineViewModel"
        const val PREFS = "phototimeline"
        const val KEY_FOLDER = "tree_uri"
        const val UNDO_DIR = "undo"
        const val CACHE_DIR = "scan-cache"
    }
}
