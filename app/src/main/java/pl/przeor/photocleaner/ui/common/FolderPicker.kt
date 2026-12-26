package pl.przeor.photocleaner.ui.common

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import pl.przeor.photocleaner.R
import pl.przeor.photocleaner.files.PhoneFolder
import java.io.File

/** Returns what opens the system's folder picker, at [startAt] when that is given; [onPicked] gets the folder the user chose there. */
@Composable
fun rememberFolderPicker(onPicked: (File) -> Unit, startAt: File? = null): () -> Unit {
    var shortcut by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null) {
            val folder = PhoneFolder.of(tree)
            if (folder != null) onPicked(folder) else shortcut = true
        }
    }
    if (shortcut) {
        AlertDialog(
            onDismissRequest = { shortcut = false },
            confirmButton = { TextButton(onClick = { shortcut = false }) { Text(stringResource(R.string.ok)) } },
            text = { Text(stringResource(R.string.folder_shortcut)) },
        )
    }
    return { picker.launch(startAt?.let(PhoneFolder::addressOf)) }
}
