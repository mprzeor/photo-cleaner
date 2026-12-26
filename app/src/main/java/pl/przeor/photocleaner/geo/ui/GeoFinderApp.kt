package pl.przeor.photocleaner.geo.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import pl.przeor.photocleaner.R
import pl.przeor.photocleaner.geo.GeoFinderViewModel
import pl.przeor.photocleaner.geo.UiState
import pl.przeor.photocleaner.ui.common.rememberFolderPicker

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GeoFinderApp(viewModel: GeoFinderViewModel, onBack: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val folder = (state as? UiState.Idle)?.folder ?: (state as? UiState.Done)?.folder
    val pickFolder = rememberFolderPicker(viewModel::onFolderPicked, startAt = folder)
    val review = state as? UiState.Review
    val busy = review?.busy == true || (state as? UiState.Done)?.busy == true
    var leaving by remember { mutableStateOf(false) }
    // A write is finished before Geo can be left, and a review does not end with one swipe.
    BackHandler(enabled = busy || review != null) { if (!busy) leaving = true }
    if (leaving) {
        AlertDialog(
            onDismissRequest = { leaving = false },
            text = { Text("Leave Geo? This review ends here. The positions written so far stay in the files.") },
            confirmButton = {
                TextButton(onClick = {
                    leaving = false
                    onBack()
                }) { Text("Leave") }
            },
            dismissButton = { TextButton(onClick = { leaving = false }) { Text("Stay") } },
        )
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
                    onPickFolder = pickFolder,
                    onScan = viewModel::startScan,
                    onDiagnostics = viewModel::runDiagnostics,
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
                    onRescan = viewModel::startScan,
                    onPickFolder = pickFolder,
                    onUndo = viewModel::undo,
                    onBack = viewModel::backToStart,
                )
            }
        }
    }
}
