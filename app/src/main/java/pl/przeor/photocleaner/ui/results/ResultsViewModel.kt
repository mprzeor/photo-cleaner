package pl.przeor.photocleaner.ui.results

import android.content.IntentSender
import android.net.Uri
import android.provider.MediaStore
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import pl.przeor.photocleaner.analysis.DuplicateGroup
import pl.przeor.photocleaner.analysis.DuplicateGrouper
import pl.przeor.photocleaner.analysis.EditedPhoto
import pl.przeor.photocleaner.analysis.ImageFeatures
import pl.przeor.photocleaner.analysis.MatchSettings
import pl.przeor.photocleaner.di.AppContainer
import pl.przeor.photocleaner.files.MediaLibrary
import pl.przeor.photocleaner.processing.ScanEngine
import pl.przeor.photocleaner.processing.ScanState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
class ResultsViewModel(private val container: AppContainer, private val engine: ScanEngine) : ViewModel() {
    private val store = container.settingsStore

    private val _settings = MutableStateFlow(store.loadMatchSettings())
    val settings: StateFlow<MatchSettings> = _settings.asStateFlow()

    private val _computing = MutableStateFlow(false)
    val computing: StateFlow<Boolean> = _computing.asStateFlow()

    /** Whether new groups are on their way; a photo that goes to the Trash meanwhile does not end that. */
    private var grouping = false

    private val _withoutOriginal = MutableStateFlow(emptySet<File>())
    /** The photos in [groups] that are edited and have no original. Looked up with them, so also after an original goes to the Trash. */
    val withoutOriginal: StateFlow<Set<File>> = _withoutOriginal.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    /** System confirmation dialogs the screen must launch to complete a trash request. */
    private val _trashRequests = MutableSharedFlow<IntentSender>(extraBufferCapacity = 1)
    val trashRequests: SharedFlow<IntentSender> = _trashRequests.asSharedFlow()

    /** Photo awaiting the user's answer in the system trash dialog. */
    private var pendingTrashKey: String? = null
    private var pendingTrashUri: Uri? = null

    private val features: Flow<List<ImageFeatures>> = engine.state
        .map { (it as? ScanState.Done)?.features ?: emptyList() }
        .distinctUntilChanged()

    private val trashed: Flow<Set<String>> = engine.state.map { it.trashed }.distinctUntilChanged()

    val totalPhotos: StateFlow<Int> = combine(features, trashed) { f, gone -> f.size - gone.size }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    /** Subfolders the scan behind these results could not list; 0 when it listed every one. */
    val unreadableFolders: StateFlow<Int> = engine.state
        .map { (it as? ScanState.Done)?.unreadableFolders ?: 0 }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    /**
     * Groups are recomputed whenever the features or the (debounced) settings change.
     * `mapLatest` cancels an in-flight computation if the user keeps dragging a slider.
     * A photo that goes to the Trash only leaves its group: the others stay as they are on screen,
     * also after a while in another app, hence `Lazily`.
     */
    val groups: StateFlow<List<DuplicateGroup>> =
        combine(features, _settings.debounce(150)) { f, s -> f to s }
            .mapLatest { (f, s) ->
                _computing.value = true
                grouping = true
                val gone = engine.state.value.trashed
                withContext(Dispatchers.Default) { DuplicateGrouper.group(f.filterNot { it.key in gone }, s) }
                    .also { grouping = false }
            }
            .combine(trashed) { groups, gone -> groups.mapNotNull { it.without(gone) } }
            .mapLatest { result ->
                _withoutOriginal.value = withContext(Dispatchers.IO) {
                    EditedPhoto.withoutOriginal(result.flatMap { group -> group.items.map { it.file } })
                }
                _computing.value = grouping
                result
            }
            .stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    // --- Settings -----------------------------------------------------------------

    fun updateSettings(s: MatchSettings) {
        _settings.value = s
        store.saveMatchSettings(s)
    }

    fun resetSettings() = updateSettings(MatchSettings())

    // --- Trash --------------------------------------------------------------------

    /**
     * Starts moving [photo] to the system Trash: finds the photo in MediaStore and
     * emits the confirmation dialog for the screen to launch. The photo is only
     * removed from the results once the user confirms ([onTrashResult]).
     *
     * The Trash only exists in MediaStore. The photo is looked up there by the path of its file
     * and by nothing else ([MediaLibrary.uriOf]): a photo that cannot be found for certain is
     * not moved.
     */
    fun requestTrash(photo: ImageFeatures) {
        viewModelScope.launch {
            try {
                val mediaUri = withContext(Dispatchers.IO) { MediaLibrary.uriOf(container.contentResolver, photo.file) }
                if (mediaUri == null) {
                    _messages.tryEmit("This photo is not in the media library, so it cannot be moved to the Trash")
                    return@launch
                }
                val pending = MediaStore.createTrashRequest(
                    container.contentResolver, listOf(mediaUri), true,
                )
                pendingTrashKey = photo.key
                pendingTrashUri = mediaUri
                _trashRequests.emit(pending.intentSender)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The media library failing, or access taken away meanwhile, must not close the app.
                Log.w(TAG, "Cannot ask for ${photo.name} to be moved to the Trash", e)
                _messages.tryEmit("Could not move the photo to the Trash: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    fun onTrashResult(confirmed: Boolean) {
        val key = pendingTrashKey ?: return
        val uri = pendingTrashUri
        pendingTrashKey = null
        pendingTrashUri = null
        viewModelScope.launch {
            // The dialog's result code is not reliable on every OEM, so ask
            // MediaStore whether the photo really is in the Trash now.
            val trashed = withContext(Dispatchers.IO) {
                uri?.let { MediaLibrary.isTrashed(container.contentResolver, it) }
            } ?: confirmed
            if (trashed) {
                engine.remove(key)
                _messages.tryEmit("Photo moved to Trash")
            } else if (confirmed) {
                _messages.tryEmit("The system did not move the photo to the Trash")
            }
        }
    }

    private val ScanState.trashed: Set<String> get() = (this as? ScanState.Done)?.trashed.orEmpty()

    private companion object {
        const val TAG = "ResultsViewModel"
    }
}
