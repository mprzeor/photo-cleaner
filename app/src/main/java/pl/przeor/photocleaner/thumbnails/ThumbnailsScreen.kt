package pl.przeor.photocleaner.thumbnails

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import pl.przeor.photocleaner.R
import pl.przeor.photocleaner.geo.io.MediaAccess
import pl.przeor.photocleaner.timeline.io.FileTimes
import pl.przeor.photocleaner.timeline.ui.openFirstAvailable

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ThumbnailsScreen(viewModel: ThumbnailsViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    val state by viewModel.state.collectAsStateWithLifecycle()
    var allFiles by remember { mutableStateOf(FileTimes.hasAccess(context)) }
    var locationRefused by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        allFiles = FileTimes.hasAccess(context)
        if (MediaAccess.hasMediaLocationPermission(context)) locationRefused = false
    }

    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { folder ->
        if (folder != null) viewModel.start(folder)
    }
    // Without this permission Android takes the location out of what the app reads.
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        locationRefused = !MediaAccess.hasMediaLocationPermission(context)
        if (!locationRefused) folderPicker.launch(null)
    }

    // The phone would put the app to sleep with the screen off.
    val view = LocalView.current
    DisposableEffect(state.running) {
        view.keepScreenOn = state.running
        onDispose { view.keepScreenOn = false }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.function_thumbnails)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back_to_start))
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(stringResource(R.string.thumbnails_about), style = MaterialTheme.typography.bodyMedium)
            when {
                state.running -> {
                    LinearProgressIndicator(
                        progress = { if (state.total == 0) 0f else state.done.toFloat() / state.total },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedButton(onClick = viewModel::cancel) { Text(stringResource(R.string.thumbnails_stop)) }
                }
                !allFiles -> {
                    Text(stringResource(R.string.thumbnails_all_files), style = MaterialTheme.typography.bodyMedium)
                    Button(onClick = { openFirstAvailable(context, FileTimes.accessSettingsIntents(context)) }) {
                        Text(stringResource(R.string.thumbnails_allow))
                    }
                }
                else -> Button(
                    onClick = {
                        val missing = MediaAccess.permissionsToRequest(context)
                        if (missing.isEmpty()) folderPicker.launch(null) else permissions.launch(missing.toTypedArray())
                    },
                ) { Text(stringResource(R.string.pick_folder)) }
            }
            if (locationRefused) ErrorText(stringResource(R.string.thumbnails_location_refused))
            state.error?.let { ErrorText(it) }
            state.target?.let { target ->
                Text(target, style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.thumbnails_counts, state.done, state.total, state.made, state.existing))
                if (state.raw > 0) Text(stringResource(R.string.thumbnails_raw, state.raw))
                if (state.failed.isNotEmpty()) {
                    ErrorText(stringResource(R.string.thumbnails_failed, state.failed.size) + "\n" + state.failed.joinToString("\n"))
                }
            }
        }
    }
}

@Composable
private fun ErrorText(text: String) = Text(text, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
