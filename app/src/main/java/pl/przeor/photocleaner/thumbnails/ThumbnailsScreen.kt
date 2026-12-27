package pl.przeor.photocleaner.thumbnails

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import pl.przeor.photocleaner.R
import pl.przeor.photocleaner.files.PhoneFolder
import pl.przeor.photocleaner.ui.common.ProgressDialog

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ThumbnailsScreen(viewModel: ThumbnailsViewModel, onBack: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()

    if (state.running) {
        ProgressDialog(stringResource(R.string.thumbnails_making), state.done, state.total, onCancel = viewModel::cancel)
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
            viewModel.folder?.let { folder ->
                Text(PhoneFolder.label(folder), style = MaterialTheme.typography.titleMedium)
                Button(onClick = viewModel::start) { Text(stringResource(R.string.thumbnails_make)) }
            }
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
