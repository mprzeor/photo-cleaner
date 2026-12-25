package pl.przeor.photocleaner.timeline.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import pl.przeor.photocleaner.R
import pl.przeor.photocleaner.timeline.ScanProgress
import pl.przeor.photocleaner.timeline.TimelineViewModel
import pl.przeor.photocleaner.timeline.io.FileTimes
import pl.przeor.photocleaner.timeline.model.MediaItem
import pl.przeor.photocleaner.timeline.scan.FolderScanner

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TimelineApp(viewModel: TimelineViewModel, onBack: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val openFailed = stringResource(R.string.open_failed)

    val undoLabel = stringResource(R.string.undo)
    LaunchedEffect(viewModel) {
        // A newer message replaces the one on screen instead of waiting behind it.
        viewModel.messages.collectLatest { message ->
            val token = message.undoToken
            val result = snackbarHostState.showSnackbar(
                message = message.text,
                actionLabel = if (token != null) undoLabel else null,
                duration = if (token != null) SnackbarDuration.Long else SnackbarDuration.Short,
            )
            if (token != null && result == SnackbarResult.ActionPerformed) viewModel.undoLastChange(token)
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) viewModel.openFolder(uri)
    }
    val legacyWritePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        viewModel.refreshFileTimeAccess()
    }
    // The "all files access" toggle lives in system settings; re-check it whenever we come back.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.refreshFileTimeAccess() }
    val requestFileTimeAccess = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            openFirstAvailable(context, FileTimes.accessSettingsIntents(context))
        } else {
            legacyWritePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
    }
    var menuOpen by remember { mutableStateOf(false) }

    val visibleItems = remember(state.items, state.showOnlyUndated) {
        if (state.showOnlyUndated) state.items.filter { !it.hasMetadataDate } else state.items
    }
    val undatedCount = remember(state.items) { state.items.count { !it.hasMetadataDate } }
    val foreignCount = remember(state.items) { state.items.count { !it.fromSamsungGalaxy } }
    val otherNameCount = remember(state.items) { state.items.count { !it.hasCameraName } }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(stringResource(R.string.function_timeline), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (state.folderName.isNotEmpty()) {
                            Text(
                                text = state.folderName,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back_to_start))
                    }
                },
                actions = {
                    if (state.folderUri != null) {
                        IconToggleButton(checked = state.showOnlyUndated, onCheckedChange = { viewModel.toggleUndatedFilter() }) {
                            Icon(
                                imageVector = Icons.Default.Warning,
                                contentDescription = stringResource(R.string.filter_undated),
                                tint = if (state.showOnlyUndated) UndatedRed else LocalContentColor.current,
                            )
                        }
                        IconButton(onClick = { viewModel.rescan() }, enabled = state.scan == null && !state.saving) {
                            Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.rescan))
                        }
                    }
                    Box {
                        IconButton(onClick = { menuOpen = true }) {
                            Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.more))
                        }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.change_folder)) },
                                enabled = !state.saving,
                                onClick = {
                                    menuOpen = false
                                    picker.launch(null)
                                },
                            )
                            if (state.folderUri != null) {
                                DropdownMenuItem(
                                    text = {
                                        Text(stringResource(if (state.newestFirst) R.string.order_oldest_first else R.string.order_newest_first))
                                    },
                                    onClick = {
                                        menuOpen = false
                                        viewModel.toggleOrder()
                                    },
                                )
                            }
                            if (state.folderUri != null) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.menu_full_rescan)) },
                                    enabled = state.scan == null && !state.saving,
                                    onClick = {
                                        menuOpen = false
                                        viewModel.rescan(useCache = false)
                                    },
                                )
                            }
                            state.undoName?.let { name ->
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.menu_undo, name), maxLines = 2, overflow = TextOverflow.Ellipsis) },
                                    enabled = !state.saving,
                                    onClick = {
                                        menuOpen = false
                                        viewModel.undoLastChange()
                                    },
                                )
                            }
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.menu_file_time_access)) },
                                onClick = {
                                    menuOpen = false
                                    requestFileTimeAccess()
                                },
                            )
                        }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            state.scan?.let { ScanProgressBar(it) }
            state.error?.let {
                Text(
                    text = it,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            if (state.unreadableFolders > 0) {
                // Not a snackbar: it stays for as long as the list it is about.
                Text(
                    text = pluralStringResource(R.plurals.unreadable_folders, state.unreadableFolders, state.unreadableFolders),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            when {
                state.folderUri == null -> EmptyState(onPick = { picker.launch(null) })
                state.items.isEmpty() && state.scan == null && state.error == null ->
                    CenteredMessage(stringResource(if (state.unreadableFolders > 0) R.string.no_media_readable else R.string.no_media))
                state.items.isEmpty() -> Unit
                else -> {
                    HintBar(total = state.items.size, undated = undatedCount, foreign = foreignCount, otherName = otherNameCount)
                    if (visibleItems.isEmpty()) {
                        CenteredMessage(stringResource(R.string.no_undated))
                    } else {
                        TimelineGrid(
                            items = visibleItems,
                            zones = state.zones,
                            newestFirst = state.newestFirst,
                            onRequestDateChange = viewModel::requestDateChange,
                            onRequestNameDate = viewModel::requestNameDate,
                            onOpen = { item -> viewModel.showDetails(item.key) },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
        }
    }

    state.detailsKey?.let { key ->
        val item = state.items.firstOrNull { it.key == key }
        if (item == null) {
            viewModel.closeDetails()
        } else if (state.pending == null) {
            MediaDetailsDialog(
                item = item,
                zone = state.zones.zoneOf(key),
                onOpen = {
                    viewModel.closeDetails()
                    if (!openExternally(context, item)) scope.launch { snackbarHostState.showSnackbar(openFailed) }
                },
                onSetNameDate = if (!item.hasMetadataDate && item.nameDate != null) {
                    { viewModel.requestNameDateFromDetails(key) }
                } else {
                    null
                },
                canRename = !state.saving && state.scan == null,
                onRename = { newName -> viewModel.rename(item, newName) },
                onDismiss = viewModel::closeDetails,
            )
        }
    }

    state.pending?.let { pending ->
        ConfirmDateChangeDialog(
            pending = pending,
            zones = state.zones,
            saving = state.saving,
            fileTimeAllowed = state.fileTimeAccess,
            onRequestFileTimeAccess = requestFileTimeAccess,
            onConfirm = viewModel::confirmDateChange,
            onDismiss = viewModel::cancelDateChange,
        )
    }
}

@Composable
private fun ScanProgressBar(progress: ScanProgress) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        if (progress.phase == FolderScanner.Phase.METADATA && progress.total > 0) {
            LinearProgressIndicator(
                progress = { progress.done.toFloat() / progress.total },
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = when (progress.phase) {
                FolderScanner.Phase.LISTING -> stringResource(R.string.scanning_listing, progress.done)
                FolderScanner.Phase.METADATA -> stringResource(R.string.scanning_metadata, progress.done, progress.total)
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun HintBar(total: Int, undated: Int, foreign: Int, otherName: Int) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
        Text(
            text = stringResource(R.string.stats, total, undated, foreign, otherName),
            style = MaterialTheme.typography.labelLarge,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            LegendSwatch(UndatedRed, stringResource(R.string.legend_undated))
            LegendSwatch(ForeignBlue, stringResource(R.string.legend_foreign))
            LegendSwatch(OtherNameGreen, stringResource(R.string.legend_other_name))
        }
        Text(
            text = stringResource(R.string.hint_drag),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun LegendSwatch(color: androidx.compose.ui.graphics.Color, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(12.dp).background(color, RoundedCornerShape(2.dp)))
        Spacer(Modifier.width(6.dp))
        Text(text, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun EmptyState(onPick: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = Icons.Default.DateRange,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(72.dp),
        )
        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.empty_title), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.empty_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(24.dp))
        Button(onClick = onPick) { Text(stringResource(R.string.pick_folder)) }
    }
}

@Composable
private fun CenteredMessage(text: String) {
    Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        Text(text, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
    }
}

/** Starts the first of [intents] that resolves to an activity. */
internal fun openFirstAvailable(context: Context, intents: List<Intent>) {
    for (intent in intents) {
        try {
            context.startActivity(intent)
            return
        } catch (e: ActivityNotFoundException) {
            // try the next one
        }
    }
}

private fun openExternally(context: Context, item: MediaItem): Boolean {
    val intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(item.uri, item.mime)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    return try {
        context.startActivity(intent)
        true
    } catch (e: ActivityNotFoundException) {
        false
    }
}
