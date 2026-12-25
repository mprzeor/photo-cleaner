package pl.przeor.photocleaner.thumbnails

import android.app.Application
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import pl.przeor.photocleaner.PhotoCleanerApp
import pl.przeor.photocleaner.R
import pl.przeor.photocleaner.geo.io.TreeWalker
import pl.przeor.photocleaner.timeline.io.FileTimes
import pl.przeor.photocleaner.timeline.io.SafOps
import pl.przeor.photocleaner.timeline.scan.MediaTypes
import java.io.File
import java.io.IOException

/** What the Thumbnails screen shows: the run under way, or how the last one went. */
data class ThumbnailsState(
    /** Where the thumbnails go, inside the phone's storage; null before the first run. */
    val target: String? = null,
    val running: Boolean = false,
    val total: Int = 0,
    val made: Int = 0,
    /** Photos that had a thumbnail already. */
    val existing: Int = 0,
    val raw: Int = 0,
    /** Photos no thumbnail could be made of, each with the reason. */
    val failed: List<String> = emptyList(),
    val error: String? = null,
) {
    val done: Int get() = made + existing + failed.size
}

class ThumbnailsViewModel(application: Application) : AndroidViewModel(application) {
    private val app: Application get() = getApplication()
    private val maker = ThumbnailMaker(application)
    private val _state = MutableStateFlow(ThumbnailsState())
    val state: StateFlow<ThumbnailsState> = _state.asStateFlow()
    private var job: Job? = null

    /** Makes a thumbnail of every photo that is directly in the picked [folder]. */
    fun start(folder: Uri) {
        if (_state.value.running || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val path = FileTimes.pathFor(app, DocumentsContract.buildDocumentUriUsingTree(folder, DocumentsContract.getTreeDocumentId(folder)))
        if (path == null) { // picked through a shortcut such as Downloads, which gives neither the name nor the location of photos
            _state.value = ThumbnailsState(error = app.getString(R.string.thumbnails_shortcut))
            return
        }
        val name = path.name
        val target = ThumbnailNames.targetOf(name)
        if (target == null) {
            _state.value = ThumbnailsState(error = app.getString(R.string.thumbnails_no_year, name))
            return
        }
        val directory = File(Environment.getExternalStorageDirectory(), target)
        if (path == directory) {
            _state.value = ThumbnailsState(error = app.getString(R.string.thumbnails_own_folder))
            return
        }
        _state.value = ThumbnailsState(target = target, running = true)
        job = viewModelScope.launch {
            try {
                (app as PhotoCleanerApp).container.startupRecovery.await() // no file is read half-written
                val (raw, photos) = withContext(Dispatchers.IO) {
                    SafOps.listChildren(app.contentResolver, folder, DocumentsContract.getTreeDocumentId(folder)) { ensureActive() }
                        // A photo in the system Trash stays in its folder under a hidden name.
                        .filter { !it.isDirectory && !TreeWalker.isHidden(it.name) }
                        .filter { !MediaTypes.isVideo(it.name, it.mime) && MediaTypes.isImage(it.name, it.mime) }
                        .partition { ThumbnailNames.isRaw(it.name) }
                }
                _state.update { it.copy(total = photos.size, raw = raw.size) }
                val names = HashSet<String>()
                for (photo in photos) {
                    withContext(Dispatchers.IO) {
                        val made = runCatching {
                            // a.heic beside a.jpg: said, not passed over as if it had its thumbnail already.
                            if (!names.add(ThumbnailNames.thumbOf(photo.name).lowercase())) throw IOException(app.getString(R.string.thumbnails_same_name))
                            maker.make(photo, directory)
                        }
                        // In here, so that the photo in hand is counted after Stop as well.
                        _state.update { s ->
                            made.fold(
                                onSuccess = { if (it) s.copy(made = s.made + 1) else s.copy(existing = s.existing + 1) },
                                onFailure = { e ->
                                    Log.w(TAG, "No thumbnail of ${photo.name}", e)
                                    s.copy(failed = s.failed + "${photo.name}: ${e.message ?: e.javaClass.simpleName}")
                                },
                            )
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Making thumbnails failed", e)
                _state.update { it.copy(error = e.message ?: e.javaClass.simpleName) }
            } finally {
                _state.update { it.copy(running = false) }
            }
        }
    }

    /** Stops after the photo in hand. What is made stays, and the next run goes on from there. */
    fun cancel() {
        job?.cancel()
    }

    private companion object {
        const val TAG = "Thumbnails"
    }
}
