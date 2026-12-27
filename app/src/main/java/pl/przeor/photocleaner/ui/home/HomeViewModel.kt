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
    val engine = ScanEngine(viewModelScope, container.appContext)

    val folder: File? = store.folder

    private val _recursive = MutableStateFlow(store.recursive)
    val recursive: StateFlow<Boolean> = _recursive.asStateFlow()

    val scanState: StateFlow<ScanState> = engine.state

    fun setRecursive(value: Boolean) {
        store.recursive = value
        _recursive.value = value
    }

    fun startScan() {
        engine.start(folder ?: return, _recursive.value)
    }

    fun cancelScan() = engine.cancel()
}
