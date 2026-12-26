package pl.przeor.photocleaner.ui.start

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.PhotoSizeSelectLarge
import androidx.compose.material.icons.filled.Place
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import pl.przeor.photocleaner.R
import pl.przeor.photocleaner.data.prefs.SettingsStore
import pl.przeor.photocleaner.files.PhoneFolder
import pl.przeor.photocleaner.ui.common.rememberFolderPicker
import java.io.File

/** What the app can do; the start screen offers one card for each, in this order. */
enum class AppFunction(
    @param:StringRes val title: Int,
    @param:StringRes val description: Int,
    val icon: ImageVector,
) {
    DUPLICATES(R.string.function_duplicates, R.string.function_duplicates_description, Icons.Default.PhotoLibrary),
    GEO(R.string.function_geo, R.string.function_geo_description, Icons.Default.Place),
    TIMELINE(R.string.function_timeline, R.string.function_timeline_description, Icons.Default.DateRange),
    THUMBNAILS(R.string.function_thumbnails, R.string.function_thumbnails_description, Icons.Default.PhotoSizeSelectLarge),
}

/** The screen the app opens with: pick the folder all functions work on, then what to do. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppStartScreen(settings: SettingsStore, onOpen: (AppFunction) -> Unit) {
    var folder by remember { mutableStateOf(settings.folder) }
    val pickFolder = rememberFolderPicker(
        onPicked = {
            settings.folder = it
            folder = it
        },
        startAt = folder,
    )
    // The folder may have been renamed or deleted in another app meanwhile.
    LifecycleResumeEffect(Unit) {
        folder = settings.folder
        onPauseOrDispose { }
    }

    Scaffold(
        topBar = { TopAppBar(title = { Text(stringResource(R.string.app_name)) }) },
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            FolderRow(folder, pickFolder)
            Text(
                text = stringResource(R.string.start_prompt),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            AppFunction.entries.forEach { function ->
                FunctionCard(function = function, enabled = folder != null, onClick = { onOpen(function) })
            }
        }
    }
}

@Composable
private fun FolderRow(folder: File?, onPick: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(Icons.Default.Folder, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        Text(
            text = folder?.let { PhoneFolder.label(it) } ?: stringResource(R.string.no_folder),
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyLarge,
        )
        OutlinedButton(onClick = onPick) {
            Text(stringResource(if (folder == null) R.string.pick_folder else R.string.change_folder))
        }
    }
}

@Composable
private fun FunctionCard(function: AppFunction, enabled: Boolean, onClick: () -> Unit) {
    Card(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 104.dp)
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Icon(
                imageVector = function.icon,
                contentDescription = null,
                modifier = Modifier.size(40.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(function.title), style = MaterialTheme.typography.titleLarge)
                Text(
                    text = stringResource(function.description),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
