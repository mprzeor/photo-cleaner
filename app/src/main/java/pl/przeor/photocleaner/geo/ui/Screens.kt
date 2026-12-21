package pl.przeor.photocleaner.geo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import pl.przeor.photocleaner.geo.UiState
import pl.przeor.photocleaner.geo.scan.FolderScanner

@Composable
fun StartScreen(
    state: UiState.Idle,
    onPickFolder: () -> Unit,
    onScan: () -> Unit,
    onGrantPermission: () -> Unit,
    onDiagnostics: () -> Unit,
    onVisualDiagnostics: () -> Unit,
    onDismissDiagnostics: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp).verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text("Fill in missing locations", style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        Spacer(Modifier.height(12.dp))
        Text(
            "Choose a folder with photos and videos. The app searches it together with all its subfolders, finds the files " +
                "without a location (or with the position 0, 0) and for each of them proposes up to four files from the same " +
                "folder tree with a similar name, taken within 30 s or nearest in time and – regardless of date and name – up to " +
                "four files that look alike (neural model plus colors and composition). Match copies only the GPS position into " +
                "the file – the capture date and all other metadata stay as they are. Set on map lets you choose the position " +
                "yourself, and Skip leaves the file unchanged.",
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(32.dp))
        Text("Folder:", style = MaterialTheme.typography.labelLarge)
        Text(
            state.folder?.displayName ?: "not selected",
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(16.dp))
        OutlinedButton(onClick = onPickFolder) {
            Text(if (state.folder == null) "Choose folder" else "Change folder")
        }
        Spacer(Modifier.height(8.dp))
        Button(onClick = onScan, enabled = state.folder != null) { Text("Scan folder") }

        Spacer(Modifier.height(24.dp))
        PermissionStatus(granted = state.mediaLocationGranted, onGrant = onGrantPermission)

        if (state.folder != null) {
            Spacer(Modifier.height(8.dp))
            if (state.diagnosing) {
                BusyIndicator()
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = onDiagnostics) { Text("GPS read diagnostics") }
                    TextButton(onClick = onVisualDiagnostics) { Text("Look diagnostics") }
                }
            }
        }
        state.notice?.let {
            Spacer(Modifier.height(16.dp))
            Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.tertiary, textAlign = TextAlign.Center)
        }
        state.error?.let {
            Spacer(Modifier.height(16.dp))
            Text(it, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
        }
    }

    state.diagnostics?.let { report ->
        AlertDialog(
            onDismissRequest = onDismissDiagnostics,
            confirmButton = { TextButton(onClick = onDismissDiagnostics) { Text("Close") } },
            title = { Text("Diagnostics") },
            text = {
                SelectionContainer {
                    Text(
                        report,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                    )
                }
            },
        )
    }
}

@Composable
private fun PermissionStatus(granted: Boolean, onGrant: () -> Unit) {
    if (granted) {
        Text(
            "Access to the location in photos: granted",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    } else {
        Text(
            "No permission to read the location in photos. Without it Android may hide the GPS tags " +
                "and every file will look as if it had none.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(4.dp))
        OutlinedButton(onClick = onGrant) { Text("Grant permission") }
    }
}

@Composable
fun ScanningScreen(state: UiState.Scanning, onCancel: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text("Scanning: ${state.folder.displayName}", style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        Spacer(Modifier.height(24.dp))
        if (state.total > 0) {
            LinearProgressIndicator(progress = { state.done.toFloat() / state.total }, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            Text(
                when (state.phase) {
                    FolderScanner.Phase.METADATA -> "Reading metadata: ${state.done} / ${state.total}"
                    FolderScanner.Phase.VISUAL -> "Analyzing looks (thumbnails and neural model): ${state.done} / ${state.total}"
                },
            )
        } else {
            CircularProgressIndicator()
            Spacer(Modifier.height(8.dp))
            Text("Listing files in the folder and its subfolders…")
        }
        Spacer(Modifier.height(24.dp))
        TextButton(onClick = onCancel) { Text("Cancel") }
    }
}

@Composable
fun DoneScreen(state: UiState.Done, onRescan: () -> Unit, onPickFolder: () -> Unit, onUndo: () -> Unit, onBack: () -> Unit) {
    val s = state.summary
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp).verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text("Done", style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(4.dp))
        Text(state.folder.displayName, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(24.dp))
        SummaryRow("Media files in the folder and subfolders", s.files)
        if (s.subfolders > 0) SummaryRow("  subfolders searched", s.subfolders)
        if (s.unreadableFolders > 0) SummaryRow("  subfolders that could not be read", s.unreadableFolders)
        if (s.unread > 0) SummaryRow("  files that could not be read (left out)", s.unread)
        if (s.hidden > 0) SummaryRow("  files whose location may be hidden from the app (left out)", s.hidden)
        SummaryRow("  without a location (or 0, 0) – to fix", s.withoutGps)
        SummaryRow("Fixed (GPS position written)", s.fixed)
        if (s.manual > 0) SummaryRow("  of which set by hand on the map", s.manual)
        SummaryRow("Skipped", s.skipped)
        SummaryRow("Without proposals (no file with GPS fits)", s.unmatched)
        SummaryRow("Format that cannot be written (skipped automatically)", s.unsupported)
        if (s.withoutGps > 0) {
            SummaryRow("Looks analyzed (thumbnails)", s.analysed)
            SummaryRow(if (s.semanticModel) "  with a neural model embedding" else "  neural model unavailable – colors and layout only", s.embedded)
        }
        if (s.hidden > 0) {
            Spacer(Modifier.height(16.dp))
            Text(
                (if (s.hidden == 1) "1 file" else "${s.hidden} files") +
                    " could only be opened read-only, and Android may hide the location in a file opened that way. " +
                    "Whether they have one is not known, so they were left out. " +
                    (if (state.mediaLocationGranted) "Scan again; if it stays so, run “GPS read diagnostics” on the start screen."
                    else "Grant the app the permission to read the location in photos (start screen) and scan again."),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        if (s.files > 0 && s.withoutGps == s.files) {
            Spacer(Modifier.height(16.dp))
            Text(
                "No file in the folder has a location. If the photos certainly have one, " +
                    (if (state.mediaLocationGranted) "run “GPS read diagnostics” on the start screen."
                    else "grant the app the permission to read the location in photos (start screen) and scan again."),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                textAlign = TextAlign.Center,
            )
        }
        state.lastResult?.let {
            Spacer(Modifier.height(16.dp))
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        }
        if (state.canUndo) {
            if (state.busy) {
                Spacer(Modifier.height(12.dp))
                BusyIndicator()
            } else {
                TextButton(onClick = onUndo) { Text("Undo") }
            }
        }
        state.error?.let {
            Spacer(Modifier.height(8.dp))
            Text("Error: $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
        }
        Spacer(Modifier.height(32.dp))
        Button(onClick = onRescan, enabled = !state.busy) { Text("Scan again") }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = onPickFolder, enabled = !state.busy) { Text("Choose another folder") }
        Spacer(Modifier.height(8.dp))
        TextButton(onClick = onBack, enabled = !state.busy) { Text("Start screen") }
    }
}

@Composable
private fun SummaryRow(label: String, value: Int) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(16.dp))
        Text(value.toString(), fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun BusyIndicator(modifier: Modifier = Modifier) {
    CircularProgressIndicator(modifier = modifier.size(18.dp), strokeWidth = 2.dp)
}

@Composable
fun ActionButtons(busy: Boolean, matchEnabled: Boolean, onSkip: () -> Unit, onSetOnMap: () -> Unit, onMatch: () -> Unit) {
    // Three buttons share one row, so they give up some of the default side padding.
    val padding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = onSkip, enabled = !busy, contentPadding = padding, modifier = Modifier.weight(1f)) {
            Text("Skip", maxLines = 1)
        }
        OutlinedButton(onClick = onSetOnMap, enabled = !busy, contentPadding = padding, modifier = Modifier.weight(1.3f)) {
            Text("Set on map", maxLines = 1)
        }
        Button(onClick = onMatch, enabled = !busy && matchEnabled, contentPadding = padding, modifier = Modifier.weight(1f)) {
            if (busy) BusyIndicator() else Text("Match", maxLines = 1)
        }
    }
}

@Composable
fun CardContainer(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Card(modifier = modifier) { content() }
}
