package pl.przeor.photocleaner.timeline

import android.app.Application
import android.content.Context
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
import kotlinx.coroutines.withContext
import pl.przeor.photocleaner.PhotoCleanerApp
import pl.przeor.photocleaner.R
import pl.przeor.photocleaner.files.FileChangedException
import pl.przeor.photocleaner.files.FileTimes
import pl.przeor.photocleaner.files.PhoneFolder
import pl.przeor.photocleaner.files.SafeWriter
import pl.przeor.photocleaner.timeline.meta.DateWriter
import pl.przeor.photocleaner.timeline.meta.MetadataReader
import pl.przeor.photocleaner.timeline.meta.Parsers
import pl.przeor.photocleaner.timeline.model.MediaItem
import pl.przeor.photocleaner.timeline.model.ZoneResolver
import pl.przeor.photocleaner.timeline.model.ZoneSource
import pl.przeor.photocleaner.timeline.scan.FolderScanner
import pl.przeor.photocleaner.timeline.ui.leavesDateAsItIs
import pl.przeor.photocleaner.timeline.ui.zoneForNameDate
import java.io.File
import java.time.ZoneId

class TimelineViewModel(application: Application) : AndroidViewModel(application) {
    private val prefs = application.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val scanner = FolderScanner()
    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()
    private val _messages = Channel<UiMessage>(Channel.BUFFERED)
    /** One-off messages for the snackbar. */
    val messages: Flow<UiMessage> = _messages.receiveAsFlow()
    private var scanJob: Job? = null

    /**
     * The last date change, kept so it can be taken back: [item] is the file right after the
     * change, [previous] the file as the list showed it before.
     */
    private class UndoRecord(val token: Long, val item: MediaItem, val written: SafeWriter.Written, val previous: MediaItem)

    private var lastUndo: UndoRecord? = null
    private var undoCounter = 0L

    private val app: Application get() = getApplication()
    private val writer: SafeWriter get() = (app as PhotoCleanerApp).container.safeWriter

    /** Files whose date was changed while a scan was running; the scan may have read them before the change. */
    private val changedDuringScan = HashMap<String, MediaItem>()

    init {
        if (restoreFolder()) rescan()
    }

    /** Shows the folder picked last time; false when there is none (any more). The caller starts the scan. */
    private fun restoreFolder(): Boolean {
        val folder = prefs.getString(KEY_FOLDER, null)?.let(::File)?.takeIf { it.isDirectory } ?: return false
        _state.update { it.copy(folder = folder, folderName = PhoneFolder.label(folder)) }
        return true
    }

    fun openFolder(folder: File) {
        // A change or an undo that is under way belongs to the folder on screen: its result goes
        // into that list. The menu does not offer the change meanwhile; this is for a picker that
        // was already open.
        if (_state.value.saving) {
            send(app.getString(R.string.folder_change_while_saving))
            return
        }
        prefs.edit().putString(KEY_FOLDER, folder.path).apply()
        forgetUndo()
        _state.update {
            it.withItems(emptyList())
                .copy(folder = folder, folderName = PhoneFolder.label(folder), error = null, pending = null, unreadableFolders = 0)
        }
        rescan()
    }

    /** Lists the folder and reads every file in it. */
    fun rescan() {
        val folder = _state.value.folder ?: return
        scanJob?.cancel()
        scanJob = viewModelScope.launch {
            changedDuringScan.clear()
            _state.update { it.copy(scan = ScanProgress(FolderScanner.Phase.LISTING, 0, 0), error = null) }
            try {
                val job = coroutineContext.job
                val scanned = scanner.scan(folder) { phase, done, total ->
                    // Called from the scanner's worker threads. A scan that was cancelled (another
                    // folder was opened) must not put its progress over the scan that replaced it:
                    // nobody would take it down again, and the refresh actions would stay disabled.
                    _state.update { if (job.isActive) it.copy(scan = ScanProgress(phase, done, total)) else it }
                }
                val items = scanned.items.map { changedDuringScan[it.key] ?: it }
                changedDuringScan.clear()
                // The confirmation dialog may be open on a file of the list that was shown while this
                // scan ran, and that the scan did not find again or found with another date.
                var dropped: Pair<PendingChange, StalePending>? = null
                _state.update {
                    val stale = it.pending.staleIn(items, it.saving)
                    dropped = it.pending?.let { pending -> stale?.let { why -> pending to why } }
                    it.withItems(items)
                        .copy(scan = null, unreadableFolders = scanned.unreadableFolders, pending = if (stale == null) it.pending else null)
                }
                dropped?.let { (pending, why) -> send(staleMessage(pending, why)) }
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
        val folder = current.folder ?: return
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
        viewModelScope.launch {
            _state.update { it.copy(saving = true) }
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val outcome = DateWriter.write(writer, pending.item, wholeSeconds, zone)
                    // The date is in the file from here on. Failing to read the file again must not turn
                    // that into a failed change: the user would be told so and lose the way to undo it.
                    val updated = try {
                        scanner.reload(pending.item)
                    } catch (e: Exception) {
                        Log.w(TAG, "Cannot read ${pending.item.name} again after the change", e)
                        pending.item.withWrittenDate(wholeSeconds, zone, outcome.zoneInFile)
                    }
                    outcome to updated
                }
            }
            result.fold(
                onSuccess = { (outcome, updated) ->
                    lastUndo = UndoRecord(token, updated, outcome.written, pending.item)
                    _state.update { s ->
                        s.withItems(s.items.map { if (it.key == updated.key) updated else it })
                            .copy(pending = null, saving = false, undoName = updated.name)
                    }
                    keepOverScan(folder, updated)
                    val message = when (outcome.written.fileTime) {
                        FileTimes.Result.UPDATED -> app.getString(R.string.date_changed_with_file_time, updated.name)
                        FileTimes.Result.FAILED -> app.getString(R.string.date_changed_file_time_failed, updated.name)
                    }
                    send(if (outcome.zoneStored) message else app.getString(R.string.date_changed_zone_not_stored, message), undoToken = token)
                },
                onFailure = { e ->
                    Log.e(TAG, "Date change failed for ${pending.item.name}", e)
                    // The file turned out not to hold the date the list shows for it: show what it
                    // holds, so that the user sees what a change would replace before asking again.
                    val seen = if (e is DateWriter.UnseenDateException) {
                        withContext(Dispatchers.IO) { runCatching { scanner.reload(pending.item) }.getOrNull() }
                    } else {
                        null
                    }
                    _state.update { s ->
                        val shown = if (seen != null) s.withItems(s.items.map { if (it.key == seen.key) seen else it }) else s
                        shown.copy(pending = null, saving = false)
                    }
                    if (seen != null) keepOverScan(folder, seen)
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
        val folder = current.folder ?: return
        if (current.saving) return
        viewModelScope.launch {
            _state.update { it.copy(saving = true, undoName = null) }
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val fileTime = writer.undo(record.written)
                    // The file is back as it was from here on, whether or not it can be read again right now.
                    val restored = try {
                        scanner.reload(record.item)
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
                    keepOverScan(folder, restored)
                    send(app.getString(undoneMessage(fileTime), restored.name))
                },
                onFailure = { e ->
                    Log.e(TAG, "Undo failed for ${record.item.name}", e)
                    // A failure of the storage leaves the undo for another try; a file that was changed since does not.
                    if (writer.canUndo(record.written)) {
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
        if (current.saving || current.scan != null) return
        viewModelScope.launch {
            _state.update { it.copy(saving = true, detailsKey = null) }
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    // The list may be behind the file, and the name is made of the date in it.
                    val fresh = MetadataReader.readMetadata(item.file, item.mime, item.isVideo)
                    DateWriter.refusal(item, fresh)?.let { throw it }
                    val renamed = PhoneFolder.rename(item.file, newName)
                    // Neither name may stand in the results of Duplicates for the file that had it before.
                    (app as PhotoCleanerApp).container.scanEngine.removeFeatures(setOf(item.file.path, renamed.path))
                    scanner.reload(item.copy(file = renamed))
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
                    send(app.getString(R.string.renamed, renamed.name))
                },
                onFailure = { e ->
                    Log.e(TAG, "Renaming ${item.name} failed", e)
                    send(app.getString(R.string.rename_failed, item.name, e.message ?: e.javaClass.simpleName))
                    if (e !is PhoneFolder.NameTakenException) rescan() // the folder may not be as the list shows it
                },
            )
        }
    }

    /** A scan that is running may have read this file before the app rewrote it: what it read is then not used. */
    private fun keepOverScan(folder: File, changed: MediaItem) {
        if (_state.value.folder == folder && scanJob?.isActive == true) changedDuringScan[changed.key] = changed
    }

    /** Timeline's screen is gone. The list stays for when it is opened again, the undo does not. */
    fun onLeft() {
        if (!_state.value.saving) forgetUndo()
    }

    /** Drops the pending undo (and the copy of the original it may hold). */
    private fun forgetUndo() {
        lastUndo?.let { writer.forget(it.written) }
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
        const val KEY_FOLDER = "folder_path"
    }
}
