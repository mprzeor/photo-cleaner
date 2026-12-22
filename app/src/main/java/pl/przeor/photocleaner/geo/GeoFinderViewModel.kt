package pl.przeor.photocleaner.geo

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import pl.przeor.photocleaner.PhotoCleanerApp
import pl.przeor.photocleaner.geo.io.MediaAccess
import pl.przeor.photocleaner.geo.io.SafOps
import pl.przeor.photocleaner.geo.model.GpsData
import pl.przeor.photocleaner.geo.model.MediaFile
import pl.przeor.photocleaner.geo.safety.undoStillPossibleAfter
import pl.przeor.photocleaner.geo.scan.CandidateFinder
import pl.przeor.photocleaner.geo.scan.FolderScanner
import pl.przeor.photocleaner.geo.scan.GpsDiagnostics
import pl.przeor.photocleaner.geo.scan.VisualDiagnostics

class GeoFinderViewModel(application: Application) : AndroidViewModel(application) {

    private val prefs = application.getSharedPreferences("geofinder", Context.MODE_PRIVATE)
    private val scanner = FolderScanner(application)
    private val operations = FixOperations(application) { forgetInDuplicates(it) }
    private val diagnostics = GpsDiagnostics(application)
    private val visualDiagnostics = VisualDiagnostics(application)

    // Current review session (declared before the state so initialisation order is safe).
    private var folder: FolderInfo? = null
    private val pool = ArrayList<MediaFile>()   // every media file in the folder and its subfolders (possible sources)
    private val queue = ArrayList<MediaFile>()  // files without a GPS position, in scan order
    private var index = 0
    private var proposals: CandidateFinder.Proposals<MediaFile> = CandidateFinder.Proposals.empty()
    private var selected = 0
    private val fixedUris = HashSet<Uri>()
    private val counts = ReviewCounts<Uri>()    // what is counted once per file, however often an undo brings it up again
    private var summary = Summary()
    private var lastResult: String? = null
    private var lastManual: GpsData? = null     // the position last set by hand, offered as the map's starting point
    private var undoable: Undoable? = null      // the write reported by lastResult, while it can still be taken back
    private var notice: String? = null          // what the start-up recovery had to report
    private var scanJob: Job? = null

    /** The diagnostics run that is under way, if any, and its number. Its report belongs to the folder it was started for. */
    private var diagnosticsJob: Job? = null
    private var diagnosticsRun = 0

    /** A finished write together with what the session looked like before it. */
    private class Undoable(val written: FixOperations.Written, val before: MediaFile, val index: Int, val manual: Boolean)

    private val _state = MutableStateFlow<UiState>(idle(loadSavedFolder()))
    val state: StateFlow<UiState> = _state.asStateFlow()

    private val app: Application get() = getApplication()

    // Writes cut short by an earlier run are rolled back when the app starts, before anything else
    // touches the files (see StartupRecovery). This waits for that and picks up what it has to report.
    private val recovery: Job = viewModelScope.launch {
        val notes = (application as PhotoCleanerApp).container.startupRecovery.geoNotes()
        if (notes.isNotEmpty()) {
            notice = notes.joinToString("\n")
            (_state.value as? UiState.Idle)?.let { _state.value = it.copy(notice = notice) }
        }
    }

    private fun idle(
        folder: FolderInfo?,
        error: String? = null,
        diagnosing: Boolean = false,
        diagnostics: String? = null,
    ) = UiState.Idle(
        folder = folder,
        error = error,
        notice = notice,
        mediaLocationGranted = MediaAccess.hasMediaLocationPermission(app),
        diagnosing = diagnosing,
        diagnostics = diagnostics,
    )

    private fun done(folder: FolderInfo) =
        UiState.Done(
            folder = folder,
            summary = summary.copy(fixed = fixedUris.size, unsupported = counts.unsupported, unmatched = counts.unmatched),
            lastResult = lastResult,
            mediaLocationGranted = MediaAccess.hasMediaLocationPermission(app),
            canUndo = undoable != null,
        )

    fun onFolderPicked(uri: Uri) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        try {
            app.contentResolver.takePersistableUriPermission(uri, flags)
        } catch (_: SecurityException) {
            // The provider does not offer a lasting grant; the folder still works until the app closes.
        }
        prefs.edit().putString(KEY_FOLDER, uri.toString()).apply()
        scanJob?.cancel()
        diagnosticsJob?.cancel() // its report would be about the folder that was just left
        folder = FolderInfo(uri, SafOps.displayName(uri))
        _state.value = idle(folder)
    }

    /** Called after the runtime permission dialog closes, so the screens show the current status. */
    fun onPermissionsResult() {
        when (val s = _state.value) {
            is UiState.Idle -> _state.value = s.copy(mediaLocationGranted = MediaAccess.hasMediaLocationPermission(app))
            is UiState.Done -> _state.value = s.copy(mediaLocationGranted = MediaAccess.hasMediaLocationPermission(app))
            else -> Unit
        }
    }

    fun startScan() {
        val target = (when (val s = _state.value) {
            is UiState.Idle -> s.folder
            is UiState.Done -> if (s.busy) return else s.folder
            is UiState.Review -> if (s.busy) return else s.folder
            is UiState.Scanning -> return
        }) ?: return
        scanJob?.cancel()
        diagnosticsJob?.cancel()
        folder = target
        // The files of the previous scan go now, with their descriptors and embeddings, not when
        // the new ones are ready: two libraries at once are too much for a big folder.
        pool.clear()
        queue.clear()
        index = 0
        proposals = CandidateFinder.Proposals.empty()
        selected = 0
        summary = Summary()
        fixedUris.clear()
        counts.clear()
        lastResult = null
        undoable = null
        notice = null
        _state.value = UiState.Scanning(target, 0, 0)
        scanJob = viewModelScope.launch {
            try {
                recovery.join()
                val job = coroutineContext.job
                val result = scanner.scan(target.treeUri) { phase, done, total ->
                    // Called from the scanner's worker threads, possibly late and out of order: progress
                    // only ever moves a scan that is still running forward. It must not bring the
                    // scanning screen back after Cancel, nor show the numbers of an earlier scan.
                    _state.update { current ->
                        val ahead = current is UiState.Scanning &&
                            (phase.ordinal > current.phase.ordinal || (phase == current.phase && done >= current.done))
                        if (job.isActive && ahead) UiState.Scanning(target, done, total, phase) else current
                    }
                }
                pool.clear(); pool.addAll(result.files)
                queue.clear(); queue.addAll(result.files.filter { it.needs.isNotEmpty() })
                index = 0
                summary = Summary(
                    files = result.files.size,
                    subfolders = result.subfolders,
                    unreadableFolders = result.unreadableFolders,
                    unread = result.files.count { !it.metadataRead },
                    hidden = result.files.count { it.metadataRead && it.positionHidden },
                    withoutGps = queue.size,
                    analysed = result.files.count { it.visual != null },
                    embedded = result.files.count { it.visual?.embedding != null },
                    semanticModel = result.semanticModel,
                )
                showCurrent()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = idle(target, error = "Scan failed: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    fun cancelScan() {
        scanJob?.cancel()
        _state.value = idle(folder ?: loadSavedFolder())
    }

    fun runDiagnostics() = diagnose("Diagnostics failed") { diagnostics.run(it) }

    fun runVisualDiagnostics() = diagnose("Look diagnostics failed") { visualDiagnostics.run(it) }

    /**
     * Runs one of the diagnostics on the folder shown and puts its report on the screen – as long
     * as that folder is still the one shown and this run is still the current one. A run can be
     * outstanding for a while (it waits for the recovery at the start of the app, then reads the
     * folder); picking another folder or starting a scan in the meantime cancels it, and what a
     * run that was overtaken still has to say is dropped.
     */
    private fun diagnose(failure: String, run: suspend (Uri) -> String) {
        val current = _state.value as? UiState.Idle ?: return
        val target = current.folder ?: return
        if (current.diagnosing) return
        _state.value = current.copy(diagnosing = true, diagnostics = null, error = null)
        diagnosticsJob?.cancel()
        val number = ++diagnosticsRun
        diagnosticsJob = viewModelScope.launch {
            val report = try {
                recovery.join()
                run(target.treeUri)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "$failure: ${e.javaClass.simpleName}: ${e.message}"
            }
            _state.update { shown ->
                val current = shown is UiState.Idle && shown.diagnosing && shown.folder == target && diagnosticsRun == number
                if (current) shown.copy(diagnosing = false, diagnostics = report) else shown
            }
        }
    }

    fun dismissDiagnostics() {
        (_state.value as? UiState.Idle)?.let { _state.value = it.copy(diagnostics = null) }
    }

    fun selectProposal(i: Int) {
        val current = _state.value as? UiState.Review ?: return
        if (current.busy || i !in proposals.all.indices) return
        selected = i
        publishReview()
    }

    /** Copies the position of the selected proposal into the current file. */
    fun match() {
        val current = _state.value as? UiState.Review ?: return
        if (current.busy) return
        val target = current.target
        val source = current.source ?: return
        write(current, "Copied to ${target.name} from ${source.name}", manual = false) {
            operations.copyFrom(target, source)
        }
    }

    /** Writes a position the user chose on the map (or typed in) into the current file. */
    fun setLocation(latitude: Double, longitude: Double) {
        val current = _state.value as? UiState.Review ?: return
        if (current.busy) return
        val gps = GpsData(latitude, longitude)
        if (latitude !in -90.0..90.0 || longitude !in -180.0..180.0 || gps.isZero) {
            _state.value = current.copy(error = "Not a valid position: $latitude, $longitude")
            return
        }
        val target = current.target
        write(current, "Set ${target.name} by hand", manual = true) {
            operations.setLocation(target, gps)
        }
    }

    /** Takes back the write the last result line reports and shows that file again. */
    fun undo() {
        val pending = undoable ?: return
        val before = _state.value
        _state.value = when (before) {
            is UiState.Review -> if (before.busy) return else before.copy(busy = true, error = null)
            is UiState.Done -> if (before.busy) return else before.copy(busy = true, error = null)
            else -> return
        }
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                runCatching { operations.undo(pending.written) }
            }
            outcome.fold(
                onSuccess = { fileTime ->
                    replace(pending.before, pending.before)
                    fixedUris -= pending.before.uri
                    if (pending.manual) summary = summary.copy(manual = summary.manual - 1)
                    undoable = null
                    lastResult = "Undone: ${pending.before.name} is as it was before" +
                        fileTimeNote(fileTime, ", except for its modification time, which could not be set back")
                    index = pending.index
                    showCurrent()
                },
                onFailure = { e ->
                    val message = "Undo failed: ${e.message ?: e.javaClass.simpleName}"
                    // A file that was changed since cannot be put back at all, and neither can one whose
                    // copy is gone, was used up or is damaged, so the offer to undo goes away.
                    val stillPossible = undoStillPossibleAfter(e)
                    if (!stillPossible) undoable = null
                    _state.value = when (before) {
                        is UiState.Review -> before.copy(error = message, canUndo = stillPossible && before.canUndo)
                        is UiState.Done -> before.copy(error = message, canUndo = stillPossible && before.canUndo)
                    }
                },
            )
        }
    }

    private fun write(current: UiState.Review, what: String, manual: Boolean, block: () -> FixOperations.Written) {
        val target = current.target
        val position = index
        _state.value = current.copy(busy = true, error = null)
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) { runCatching(block) }
            outcome.fold(
                onSuccess = { written ->
                    val gps = written.gps
                    // The fixed file now has a position, so it can be proposed for the files that follow.
                    replace(target, target.copy(gps = gps, gpsZero = false))
                    fixedUris += target.uri
                    if (manual) {
                        lastManual = gps
                        summary = summary.copy(manual = summary.manual + 1)
                    }
                    undoable = Undoable(written, target, position, manual)
                    lastResult = "$what: GPS ${gps.format()}" +
                        fileTimeNote(written.fileTime, ". The file's modification time could not be kept, so it is now the time of this write")
                    index++
                    showCurrent()
                },
                onFailure = { e ->
                    _state.value = current.copy(busy = false, error = e.message ?: e.javaClass.simpleName)
                },
            )
        }
    }

    /**
     * Has the Duplicates part read the file at [uri] again the next time it scans; false when
     * that could not be done. It keeps what it read from a file for as long as the file's size
     * and modification time stay as they were, and a write or an undo here gives the time back
     * and may leave the size as it was.
     *
     * Called by [FixOperations] inside the write, before the time is given back, and waited
     * for: left to this screen to do afterwards, it would not be done when the app is closed in
     * between, and the file would then pass for the one that was read before.
     */
    private fun forgetInDuplicates(uri: Uri): Boolean = try {
        runBlocking { (app as PhotoCleanerApp).container.scanEngine.forget(uri) }
        true
    } catch (e: Exception) {
        Log.w(TAG, "Cannot drop what the Duplicates part remembers of $uri", e)
        false
    }

    fun skip() {
        val current = _state.value as? UiState.Review ?: return
        if (current.busy) return
        summary = summary.copy(skipped = summary.skipped + 1)
        undoable = null // the result line moves on to this skip
        lastResult = "Skipped: ${current.target.name}"
        index++
        _state.value = current.copy(busy = true, error = null)
        viewModelScope.launch { showCurrent() }
    }

    fun finishReview() {
        val current = _state.value as? UiState.Review ?: return
        if (current.busy) return
        _state.value = done(current.folder)
    }

    fun backToStart() {
        if ((_state.value as? UiState.Done)?.busy == true) return
        scanJob?.cancel()
        _state.value = idle(folder ?: loadSavedFolder())
    }

    /**
     * Shows the next file that can be written to, with or without proposals, or finishes. After
     * an undo this walks over files it has passed before; [counts] takes each of them once.
     *
     * Finding the proposals compares the file with every file of the pool, which takes a while
     * once the tree holds thousands of them, so it runs off the main thread; callers leave the
     * screen busy meanwhile.
     */
    private suspend fun showCurrent() {
        val currentFolder = folder ?: return
        while (index < queue.size) {
            val target = queue[index]
            if (operations.writeBlocker(target) != null) {
                counts.passedOver(target.uri)
                index++
                continue
            }
            val candidates = pool.toList() // the pool itself is only ever touched on the main thread
            proposals = withContext(Dispatchers.Default) { CandidateFinder.find(target, candidates) }
            // A file without proposals is still shown: its position can be set by hand on the map.
            counts.shown(target.uri, withProposals = !proposals.isEmpty)
            selected = 0
            publishReview()
            return
        }
        _state.value = done(currentFolder)
    }

    private fun publishReview() {
        val currentFolder = folder ?: return
        _state.value = UiState.Review(
            folder = currentFolder,
            target = queue[index],
            proposals = proposals,
            selected = selected,
            position = index + 1,
            total = queue.size,
            lastManualLocation = lastManual,
            lastResult = lastResult,
            canUndo = undoable != null,
        )
    }

    private fun replace(old: MediaFile, new: MediaFile) {
        pool.indexOfFirst { it.uri == old.uri }.takeIf { it >= 0 }?.let { pool[it] = new }
        queue.indexOfFirst { it.uri == old.uri }.takeIf { it >= 0 }?.let { queue[it] = new }
    }

    private fun loadSavedFolder(): FolderInfo? {
        val saved = prefs.getString(KEY_FOLDER, null)?.let(Uri::parse) ?: return null
        val stillGranted = app.contentResolver.persistedUriPermissions.any { it.uri == saved && it.isWritePermission }
        if (!stillGranted) return null
        return FolderInfo(saved, SafOps.displayName(saved)).also { folder = it }
    }

    private companion object {
        const val TAG = "GeoFinderViewModel"
        const val KEY_FOLDER = "folder_tree_uri"
    }
}
