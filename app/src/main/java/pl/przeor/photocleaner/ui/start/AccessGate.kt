package pl.przeor.photocleaner.ui.start

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import pl.przeor.photocleaner.R
import pl.przeor.photocleaner.files.StorageAccess

/** Shows [app] once the app has the access all of its functions need (see [StorageAccess]), and until then asks for it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AccessGate(app: @Composable () -> Unit) {
    val context = LocalContext.current
    var allFiles by remember { mutableStateOf(StorageAccess.hasAllFiles()) }
    var media by remember { mutableStateOf(StorageAccess.hasPermissions(context)) }
    var refused by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { // back from the settings
        allFiles = StorageAccess.hasAllFiles()
        media = StorageAccess.hasPermissions(context)
    }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        media = StorageAccess.hasPermissions(context)
        refused = !media
    }
    if (allFiles && media) return app()

    Scaffold(topBar = { TopAppBar(title = { Text(stringResource(R.string.app_name)) }) }) { padding ->
        Column(
            modifier = Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (!allFiles) {
                Text(stringResource(R.string.access_all_files), style = MaterialTheme.typography.bodyLarge)
                Button(onClick = { context.startActivity(StorageAccess.allFilesSettings(context)) }) {
                    Text(stringResource(R.string.access_all_files_allow))
                }
            } else {
                Text(stringResource(R.string.access_media), style = MaterialTheme.typography.bodyLarge)
                Button(onClick = { request.launch(StorageAccess.PERMISSIONS) }) { Text(stringResource(R.string.access_media_allow)) }
                if (refused) {
                    Text(stringResource(R.string.access_media_refused), color = MaterialTheme.colorScheme.error)
                    OutlinedButton(onClick = { context.startActivity(StorageAccess.appSettings(context)) }) {
                        Text(stringResource(R.string.access_settings))
                    }
                }
            }
        }
    }
}
