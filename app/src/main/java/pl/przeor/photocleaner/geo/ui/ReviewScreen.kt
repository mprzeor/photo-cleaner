package pl.przeor.photocleaner.geo.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.compose.SubcomposeAsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.video.VideoFrameDecoder
import coil3.video.videoFramePercent
import pl.przeor.photocleaner.files.PhoneFolder
import pl.przeor.photocleaner.geo.UiState
import pl.przeor.photocleaner.geo.model.MediaFile
import pl.przeor.photocleaner.geo.scan.CandidateFinder
import pl.przeor.photocleaner.geo.vision.VisualSimilarity
import java.io.File

@Composable
fun ReviewScreen(
    state: UiState.Review,
    onMatch: () -> Unit,
    onSkip: () -> Unit,
    onSetLocation: (latitude: Double, longitude: Double) -> Unit,
    onSelectProposal: (Int) -> Unit,
    onUndo: () -> Unit,
    onFinish: () -> Unit,
) {
    val context = LocalContext.current
    val imageLoader = remember(context) {
        ImageLoader.Builder(context)
            .components { add(VideoFrameDecoder.Factory()) }
            .crossfade(true)
            .build()
    }
    // The map picker takes over the whole screen; it closes by itself when the next file comes up.
    var picking by rememberSaveable(state.target.file.path) { mutableStateOf(false) }
    if (picking) {
        LocationPicker(
            file = state.target,
            // A proposal is most likely close to the right place; failing that, the last spot set by hand.
            start = state.source?.gps ?: state.lastManualLocation,
            imageLoader = imageLoader,
            onPick = { latitude, longitude ->
                picking = false
                onSetLocation(latitude, longitude)
            },
            onDismiss = { picking = false },
        )
        return
    }
    // Smaller type than the rest of the app: every line saved here is room for the previews.
    MaterialTheme(typography = MaterialTheme.typography.scaled(TYPE_SCALE)) {
        ReviewContent(state, imageLoader, onMatch, onSkip, { picking = true }, onSelectProposal, onUndo, onFinish)
    }
}

@Composable
private fun ReviewContent(
    state: UiState.Review,
    imageLoader: ImageLoader,
    onMatch: () -> Unit,
    onSkip: () -> Unit,
    onSetOnMap: () -> Unit,
    onSelectProposal: (Int) -> Unit,
    onUndo: () -> Unit,
    onFinish: () -> Unit,
) {
    val proposal = state.selectedProposal

    // Full-screen comparison: page 0 is the file being fixed, then every proposal in list order.
    val viewerEntries = remember(state.target, state.proposals) {
        listOf(ViewerEntry(state.target, "File to fix", null)) +
            state.proposals.all.mapIndexed { i, c ->
                ViewerEntry(
                    c.file,
                    "Proposal ${i + 1} · ${if (CandidateFinder.isWeakLook(c)) "weak similarity" else kindLabel(c.kind)}" +
                        (c.similarity?.let { " · look ${formatSimilarity(it)}" } ?: ""),
                    i,
                )
            }
    }
    var viewerPage by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(state.target.file) { viewerPage = null }
    viewerPage?.let { page ->
        FullScreenViewer(
            entries = viewerEntries,
            initialPage = page,
            selectedProposal = state.selected,
            imageLoader = imageLoader,
            onSelectProposal = onSelectProposal,
            onDismiss = { viewerPage = null },
        )
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    "File ${state.position} of ${state.total} · no GPS position",
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    PhoneFolder.label(state.folder),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            TextButton(onClick = onFinish, enabled = !state.busy) { Text("Finish") }
        }
        Spacer(Modifier.height(4.dp))

        // Aspect ratio (width / height) of every preview decoded so far, keyed by file: it decides
        // whether the two cards sit next to each other or one above the other.
        val aspects = remember { mutableStateMapOf<File, Float>() }
        // Where each file sits matters only when subfolders are in play; a flat folder keeps the cards shorter.
        val showFolders = remember(state.target, state.proposals) {
            state.target.folder.isNotEmpty() || state.proposals.all.any { it.file.folder.isNotEmpty() }
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            if (proposal == null) {
                // Nothing to compare with: the file gets the whole area.
                MediaCard(
                    file = state.target,
                    label = "File to fix",
                    showFolder = showFolders,
                    imageLoader = imageLoader,
                    modifier = Modifier.fillMaxSize(),
                    onAspect = {},
                    onOpen = { viewerPage = 0 },
                )
            } else {
                val sideBySide = CompareLayout.sideBySide(
                    aspects = listOf(aspects[state.target.file], aspects[proposal.file.file]),
                    width = maxWidth.value,
                    height = maxHeight.value,
                    gap = CARD_GAP.value,
                    chromeWidth = CARD_CHROME_WIDTH.value,
                    chromeHeight = (CARD_CHROME_HEIGHT + if (showFolders) CARD_FOLDER_LINE else 0.dp).value,
                )
                TwoUp(sideBySide, CARD_GAP, Modifier.fillMaxSize()) {
                    MediaCard(
                        file = state.target,
                        label = "File to fix",
                        showFolder = showFolders,
                        imageLoader = imageLoader,
                        onAspect = { aspects[state.target.file] = it },
                        onOpen = { viewerPage = 0 },
                    )
                    MediaCard(
                        file = proposal.file,
                        label = "Proposal ${state.selected + 1}/${state.proposals.all.size}",
                        showFolder = showFolders,
                        imageLoader = imageLoader,
                        onAspect = { aspects[proposal.file.file] = it },
                        onOpen = { viewerPage = 1 + state.selected },
                    )
                }
            }
        }

        Spacer(Modifier.height(6.dp))
        val metadataFiles = state.proposals.byMetadata.map { it.file.file }.toSet()
        val looksFiles = state.proposals.byLooks.map { it.file.file }.toSet()
        ProposalSection(
            title = "By name and time",
            emptyText = "no files with a similar name or a known time",
            proposals = state.proposals.byMetadata,
            offset = 0,
            selectedFile = state.source?.file,
            targetFolder = state.target.folder,
            alsoOnOtherList = looksFiles,
            otherListNote = "also by look",
            imageLoader = imageLoader,
            enabled = !state.busy,
            onSelect = onSelectProposal,
        )
        Spacer(Modifier.height(4.dp))
        ProposalSection(
            title = "By look (regardless of date and name)",
            emptyText = if (state.target.visual == null) "no preview of this file – looks cannot be compared"
            else "no useful file has a preview",
            proposals = state.proposals.byLooks,
            offset = state.proposals.byMetadata.size,
            selectedFile = state.source?.file,
            targetFolder = state.target.folder,
            alsoOnOtherList = metadataFiles,
            otherListNote = "also by name/time",
            imageLoader = imageLoader,
            enabled = !state.busy,
            onSelect = onSelectProposal,
        )
        Spacer(Modifier.height(6.dp))
        if (proposal == null) {
            Text(
                "No proposals for this file – set its location on the map, or skip it.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.tertiary,
                fontWeight = FontWeight.SemiBold,
            )
        } else {
            MatchKindLine(state.target, proposal)
            WillWriteLine(state.target, proposal.file)
        }
        state.error?.let {
            Text("Error: $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        // The result of the previous step; while it reports a write, that write can be taken back here
        // (also after an error, so that a failed undo can be tried again).
        val result = state.lastResult?.takeIf { state.error == null }
        if (result != null || state.canUndo) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    result.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (state.canUndo) UndoLink(enabled = !state.busy, onClick = onUndo)
            }
        }
        Spacer(Modifier.height(8.dp))
        ActionButtons(
            busy = state.busy,
            matchEnabled = state.source?.gps?.let { positionAsStored(state.target.isVideo, it) } != null,
            onSkip = onSkip,
            onSetOnMap = onSetOnMap,
            onMatch = onMatch,
        )
    }
}

/** A text-sized button: the review screen has no height to spare for a regular one. */
@Composable
private fun UndoLink(enabled: Boolean, onClick: () -> Unit) {
    Text(
        "Undo",
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.SemiBold,
        color = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    )
}

@Composable
private fun ProposalSection(
    title: String,
    emptyText: String,
    proposals: List<CandidateFinder.Candidate<MediaFile>>,
    /** Index of the first chip of this section within `Proposals.all`. */
    offset: Int,
    selectedFile: File?,
    /** Folder of the file being fixed; a chip says where its file is when that is somewhere else. */
    targetFolder: String,
    /** Files that the other section lists too; their chips get [otherListNote]. */
    alsoOnOtherList: Set<File>,
    otherListNote: String,
    imageLoader: ImageLoader,
    enabled: Boolean,
    onSelect: (Int) -> Unit,
) {
    Text(
        if (proposals.isEmpty()) "$title: $emptyText" else "$title (${proposals.size})",
        style = MaterialTheme.typography.labelMedium,
        color = if (proposals.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
    if (proposals.isEmpty()) return
    Spacer(Modifier.height(2.dp))
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        itemsIndexed(proposals, key = { _, c -> c.file.file.path }) { i, candidate ->
            val index = offset + i
            ProposalChip(
                index = index,
                candidate = candidate,
                selected = candidate.file.file == selectedFile,
                note = if (candidate.file.file in alsoOnOtherList) otherListNote else null,
                folder = candidate.file.folder.takeIf { it != targetFolder }?.let(::formatFolder),
                imageLoader = imageLoader,
                modifier = Modifier.clickable(enabled = enabled) { onSelect(index) },
            )
        }
    }
}

@Composable
private fun ProposalChip(
    index: Int,
    candidate: CandidateFinder.Candidate<MediaFile>,
    selected: Boolean,
    note: String?,
    /** Where the file is, when it is not in the folder of the file being fixed. */
    folder: String?,
    imageLoader: ImageLoader,
    modifier: Modifier = Modifier,
) {
    val file = candidate.file
    val weak = CandidateFinder.isWeakLook(candidate)
    Card(
        modifier = modifier.width(184.dp),
        border = if (selected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
        colors = CardDefaults.cardColors(
            containerColor = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Row(Modifier.padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Thumbnail(file, imageLoader, Modifier.size(44.dp))
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    "${index + 1}. ${file.name}",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    listOfNotNull(
                        if (weak) "weak similarity" else kindLabel(candidate.kind),
                        candidate.similarity?.let { "look ${formatSimilarity(it)}" },
                        candidate.timeDeltaMs?.let { formatTimeDelta(it) },
                        note,
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (weak) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                folder?.let {
                    Text(
                        "folder: $it",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.tertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun MatchKindLine(target: MediaFile, candidate: CandidateFinder.Candidate<MediaFile>) {
    val delta = candidate.timeDeltaMs?.let {
        if (it == 0L) "taken at the same time as the file to fix" else "taken ${formatTimeDelta(it)} than the file to fix"
    }
    val look = candidate.similarity?.let { "look similarity ${formatSimilarity(it)}" }
    val breakdown = target.visual?.let { t -> candidate.file.visual?.let { VisualSimilarity.compare(t, it) } }
    val text: String
    val color: Color
    val bold: Boolean
    when (candidate.kind) {
        CandidateFinder.Kind.NAME -> {
            text = listOfNotNull("Matched by file name", delta, look).joinToString(" · ")
            color = MaterialTheme.colorScheme.onSurfaceVariant
            bold = false
        }
        CandidateFinder.Kind.TIME -> {
            text = listOfNotNull("Matched by capture time: ${delta ?: "difference unknown"}", look).joinToString(" · ")
            color = MaterialTheme.colorScheme.tertiary
            bold = false
        }
        CandidateFinder.Kind.VISUAL -> {
            val similarity = candidate.similarity ?: 0f
            val engines = breakdown?.let { b ->
                b.semantic?.let { "neural model ${formatSimilarity(it)}, colors and layout ${formatSimilarity(b.classic)}" }
                    ?: "colors and layout only – neural model unavailable"
            }
            val weak = CandidateFinder.isWeakLook(candidate)
            val what = when {
                weak -> "weak similarity, below ${formatSimilarity(CandidateFinder.VISUAL_THRESHOLD)} – probably a different place"
                similarity >= VisualSimilarity.NEAR_DUPLICATE -> "almost the same shot"
                else -> "similar scene"
            }
            text = "Matched by look ($look" + (engines?.let { ": $it" } ?: "") + "): $what" +
                (delta?.let { " · $it" } ?: "") +
                ". Date and name were not taken into account – this is no proof that it is the same place, compare the previews."
            color = if (weak) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.tertiary
            bold = true
        }
        CandidateFinder.Kind.NEAREST -> {
            text = "Only the nearest in time: ${delta ?: "difference unknown"}" + (look?.let { " · $it" } ?: "") +
                ". No similar name and no close time – check that it is the same place and time."
            color = MaterialTheme.colorScheme.error
            bold = true
        }
    }
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = color,
        fontWeight = if (bold) FontWeight.SemiBold else null,
    )
}

@Composable
private fun WillWriteLine(target: MediaFile, source: MediaFile) {
    val gps = source.gps
    val writable = gps != null && positionAsStored(target.isVideo, gps) != null
    Text(
        formatWillWrite(target.name, target.isVideo, gps),
        style = MaterialTheme.typography.bodySmall,
        color = if (writable) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
        maxLines = 3,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
internal fun Thumbnail(
    file: MediaFile,
    imageLoader: ImageLoader,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    /** Receives width / height of the preview once it is decoded. */
    onAspect: ((Float) -> Unit)? = null,
) {
    val context = LocalContext.current
    Box(
        modifier
            .clip(RoundedCornerShape(8.dp))
            .background(Color.Black.copy(alpha = 0.6f))
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        val request = remember(file.file) {
            ImageRequest.Builder(context)
                .data(file.file)
                .apply { if (file.isVideo) videoFramePercent(0.1) }
                .build()
        }
        SubcomposeAsyncImage(
            model = request,
            imageLoader = imageLoader,
            contentDescription = file.name,
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize(),
            onSuccess = { success ->
                val image = success.result.image
                if (image.width > 0 && image.height > 0) {
                    onAspect?.invoke(image.width.toFloat() / image.height)
                }
            },
            loading = { CircularProgressIndicator(Modifier.padding(16.dp)) },
            error = {
                Text(
                    "No preview",
                    color = Color.White,
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(4.dp),
                )
            },
        )
    }
}

/** Lays out exactly two children of equal size, next to each other or one above the other. */
@Composable
private fun TwoUp(sideBySide: Boolean, gap: Dp, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Layout(content = content, modifier = modifier) { measurables, constraints ->
        // Always placed in a bounded box (the weighted slot of the review column).
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val gapPx = gap.roundToPx()
        val childWidth = if (sideBySide) (width - gapPx) / 2 else width
        val childHeight = if (sideBySide) height else (height - gapPx) / 2
        val childConstraints = Constraints.fixed(childWidth.coerceAtLeast(0), childHeight.coerceAtLeast(0))
        val placeables = measurables.map { it.measure(childConstraints) }
        layout(width, height) {
            placeables.forEachIndexed { i, placeable ->
                if (sideBySide) placeable.placeRelative(i * (childWidth + gapPx), 0)
                else placeable.placeRelative(0, i * (childHeight + gapPx))
            }
        }
    }
}

@Composable
private fun MediaCard(
    file: MediaFile,
    label: String,
    /** Adds a line saying which folder of the scanned tree the file is in. */
    showFolder: Boolean,
    imageLoader: ImageLoader,
    modifier: Modifier = Modifier,
    onAspect: (Float) -> Unit,
    onOpen: () -> Unit,
) {
    CardContainer(modifier) {
        Column(Modifier.fillMaxSize().padding(CARD_PADDING)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    label,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    if (file.isVideo) "VIDEO" else "PHOTO",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(MaterialTheme.colorScheme.secondaryContainer)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
            Spacer(Modifier.height(4.dp))
            // A tap opens the full-screen viewer; the picture itself gets all the remaining height.
            Thumbnail(file, imageLoader, Modifier.weight(1f).fillMaxWidth(), onClick = onOpen, onAspect = onAspect)
            Spacer(Modifier.height(4.dp))
            Text(file.name, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (showFolder) {
                Text(
                    "Folder: ${formatFolder(file.folder)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                "Date: ${formatTakenAt(file)}",
                style = MaterialTheme.typography.bodySmall,
                // Informational only: a missing date is not something this app fills in.
                color = if (file.hasDate) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row {
                Text(
                    "GPS: ${formatGps(file)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (file.hasGps) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Text(formatSize(file.size), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
        }
    }
}

/** Type scale of the review screen relative to the rest of the app. */
private const val TYPE_SCALE = 0.85f
private val CARD_GAP = 10.dp
private val CARD_PADDING = 8.dp
/** Width a card spends on padding. */
private val CARD_CHROME_WIDTH = CARD_PADDING * 2
/** Height a card spends on padding, the caption row and the three metadata lines (at [TYPE_SCALE]). */
private val CARD_CHROME_HEIGHT = 84.dp
/** Extra height of a card when it also names the folder of its file. */
private val CARD_FOLDER_LINE = 14.dp
