package pl.przeor.photocleaner.geo.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import pl.przeor.photocleaner.R
import pl.przeor.photocleaner.geo.GeoFinderViewModel
import pl.przeor.photocleaner.geo.UiState
import pl.przeor.photocleaner.geo.io.MediaAccess

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GeoFinderApp(viewModel: GeoFinderViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    val state by viewModel.state.collectAsStateWithLifecycle()
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) viewModel.onFolderPicked(uri)
    }

    var scanAfterPermission by remember { mutableStateOf(false) }
    val permissionRequest = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        viewModel.onPermissionsResult()
        if (scanAfterPermission) {
            scanAfterPermission = false
            viewModel.startScan()
        }
    }

    fun requestPermissions(thenScan: Boolean) {
        val missing = MediaAccess.permissionsToRequest(context)
        if (missing.isEmpty()) {
            if (thenScan) viewModel.startScan()
        } else {
            scanAfterPermission = thenScan
            permissionRequest.launch(missing.toTypedArray())
        }
    }

    Scaffold(
        topBar = {
            // Only Geo's first screen carries a title bar; the other screens give that space to their
            // content, and the system Back gesture leads from them to the app's start screen.
            if (state is UiState.Idle) {
                TopAppBar(
                    title = { Text(stringResource(R.string.function_geo)) },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back_to_start))
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    ),
                )
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
            when (val s = state) {
                is UiState.Idle -> StartScreen(
                    state = s,
                    onPickFolder = { folderPicker.launch(s.folder?.treeUri) },
                    onScan = { requestPermissions(thenScan = true) },
                    onGrantPermission = { requestPermissions(thenScan = false) },
                    onDiagnostics = viewModel::runDiagnostics,
                    onVisualDiagnostics = viewModel::runVisualDiagnostics,
                    onDismissDiagnostics = viewModel::dismissDiagnostics,
                )
                is UiState.Scanning -> ScanningScreen(state = s, onCancel = viewModel::cancelScan)
                is UiState.Review -> ReviewScreen(
                    state = s,
                    onMatch = viewModel::match,
                    onSkip = viewModel::skip,
                    onSetLocation = viewModel::setLocation,
                    onSelectProposal = viewModel::selectProposal,
                    onUndo = viewModel::undo,
                    onFinish = viewModel::finishReview,
                )
                is UiState.Done -> DoneScreen(
                    state = s,
                    onRescan = { requestPermissions(thenScan = true) },
                    onPickFolder = { folderPicker.launch(s.folder.treeUri) },
                    onUndo = viewModel::undo,
                    onBack = viewModel::backToStart,
                )
            }
        }
    }
}
