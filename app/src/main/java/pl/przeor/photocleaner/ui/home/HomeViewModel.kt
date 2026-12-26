package pl.przeor.photocleaner.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import pl.przeor.photocleaner.di.AppContainer
import pl.przeor.photocleaner.processing.ScanEngine
import pl.przeor.photocleaner.processing.ScanState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

class HomeViewModel(container: AppContainer) : ViewModel() {
    private val store = container.settingsStore
    val engine = ScanEngine(viewModelScope)

    private val _folder = MutableStateFlow(store.folder)
    val folder: StateFlow<File?> = _folder.asStateFlow()

    private val _recursive = MutableStateFlow(store.recursive)
    val recursive: StateFlow<Boolean> = _recursive.asStateFlow()

    val scanState: StateFlow<ScanState> = engine.state

    fun onFolderPicked(folder: File) {
        store.folder = folder
        _folder.value = folder
        engine.reset() // previous results belong to another folder
    }

    fun setRecursive(value: Boolean) {
        store.recursive = value
        _recursive.value = value
    }

    fun startScan() {
        val target = _folder.value ?: return
        engine.start(target, _recursive.value)
    }

    fun cancelScan() = engine.cancel()
}
