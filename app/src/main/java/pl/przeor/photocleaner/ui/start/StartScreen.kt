package pl.przeor.photocleaner.ui.start

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.PhotoSizeSelectLarge
import androidx.compose.material.icons.filled.Place
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import pl.przeor.photocleaner.R
import pl.przeor.photocleaner.di.RecoveredFiles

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

/**
 * The screen the app opens with: pick what to do.
 *
 * It also is where copies end up being offered that the app rescued and could only keep in its
 * own folder (see [RecoveredFiles]): [rescuedCopies] says how many there are, [saveRescuedCopies]
 * puts them into a folder the user picks.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppStartScreen(
    onOpen: (AppFunction) -> Unit,
    rescuedCopies: suspend () -> Int = { 0 },
    saveRescuedCopies: suspend (folder: Uri) -> RecoveredFiles.Exported = { RecoveredFiles.Exported(0, 0) },
) {
    var waiting by remember { mutableIntStateOf(0) }
    var saving by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf<RecoveredFiles.Exported?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { waiting = rescuedCopies() }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { folder ->
        if (folder != null && !saving) {
            saving = true
            scope.launch {
                try {
                    val result = saveRescuedCopies(folder)
                    saved = result
                    waiting = result.left
                } finally {
                    saving = false
                }
            }
        }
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
            Text(
                text = stringResource(R.string.start_prompt),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            AppFunction.entries.forEach { function ->
                FunctionCard(function = function, onClick = { onOpen(function) })
            }
            if (waiting > 0 || saved != null) {
                RescuedCopiesCard(waiting = waiting, saved = saved, saving = saving, onSave = { folderPicker.launch(null) })
            }
        }
    }
}

/** What the app rescued and could not put where other apps reach it, with the way out of there. */
@Composable
private fun RescuedCopiesCard(waiting: Int, saved: RecoveredFiles.Exported?, saving: Boolean, onSave: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (saved != null && saved.saved > 0) {
                Text(
                    text = pluralStringResource(R.plurals.rescued_saved, saved.saved, saved.saved),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            if (waiting > 0) {
                Text(
                    text = pluralStringResource(R.plurals.rescued_waiting, waiting, waiting),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = stringResource(if (saved != null) R.string.rescued_not_saved else R.string.rescued_description),
                    style = MaterialTheme.typography.bodyMedium,
                )
                OutlinedButton(onClick = onSave, enabled = !saving) {
                    Text(stringResource(if (saving) R.string.rescued_saving else R.string.rescued_save))
                }
            }
        }
    }
}

@Composable
private fun FunctionCard(function: AppFunction, onClick: () -> Unit) {
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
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
