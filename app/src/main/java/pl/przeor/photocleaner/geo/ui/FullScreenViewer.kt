package pl.przeor.photocleaner.geo.ui

import android.net.Uri
import android.widget.MediaController
import android.widget.VideoView
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.ImageLoader
import coil3.compose.SubcomposeAsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.video.videoFramePercent
import pl.przeor.photocleaner.geo.model.MediaFile

/** One page of the viewer: the file, a caption, and the proposal index when it is a proposal. */
data class ViewerEntry(
    val file: MediaFile,
    val title: String,
    /** Index into `Proposals.all`, null for the file being fixed. */
    val proposalIndex: Int?,
)

/**
 * Full-screen comparison of the file being fixed with the proposals: swipe between pages, pinch or
 * double-tap to zoom a photo, tap the play button to watch a video. A proposal page can be made the
 * selected one without leaving the viewer.
 */
@Composable
fun FullScreenViewer(
    entries: List<ViewerEntry>,
    initialPage: Int,
    selectedProposal: Int,
    imageLoader: ImageLoader,
    onSelectProposal: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    if (entries.isEmpty()) return
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        val pagerState = rememberPagerState(initialPage = initialPage.coerceIn(0, entries.lastIndex)) { entries.size }
        val current = entries[pagerState.currentPage.coerceIn(0, entries.lastIndex)]
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            HorizontalPager(state = pagerState, modifier = Modifier.fillMaxSize()) { page ->
                val entry = entries[page]
                if (entry.file.isVideo) {
                    VideoPage(entry.file, imageLoader, isCurrent = page == pagerState.currentPage)
                } else {
                    ZoomableImage(entry.file, imageLoader)
                }
            }

            Column(
                Modifier
                    .align(Alignment.TopStart)
                    .fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.75f), Color.Transparent)))
                    .statusBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(current.title, color = Color.White, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(
                            // With subfolders in play the name alone does not say which file this is.
                            if (current.file.folder.isEmpty()) current.file.name else "${current.file.folder}/${current.file.name}",
                            color = Color.White,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            "Date: ${formatTakenAt(current.file)} · GPS: ${formatGps(current.file)}",
                            color = Color.White.copy(alpha = 0.85f),
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "Close", tint = Color.White)
                    }
                }
            }

            Column(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.75f))))
                    .navigationBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    "${pagerState.currentPage + 1} / ${entries.size} · swipe to compare · double-tap to zoom",
                    color = Color.White.copy(alpha = 0.85f),
                    style = MaterialTheme.typography.labelSmall,
                    textAlign = TextAlign.Center,
                )
                current.proposalIndex?.let { index ->
                    Spacer(Modifier.height(6.dp))
                    if (index == selectedProposal) {
                        Text("Selected proposal", color = Color.White, style = MaterialTheme.typography.labelMedium)
                    } else {
                        Button(onClick = { onSelectProposal(index) }) { Text("Select this proposal") }
                    }
                }
            }
        }
    }
}

/**
 * A photo that can be pinched and panned. Single-finger drags are left to the pager while the
 * picture is not zoomed, so swiping between pages keeps working.
 */
@Composable
private fun ZoomableImage(file: MediaFile, imageLoader: ImageLoader) {
    val context = LocalContext.current
    var scale by remember(file.file) { mutableFloatStateOf(1f) }
    var offset by remember(file.file) { mutableStateOf(Offset.Zero) }
    var containerSize by remember { mutableStateOf(IntSize.Zero) }

    fun clamp(candidate: Offset, atScale: Float): Offset {
        val maxX = (atScale - 1f) * containerSize.width / 2f
        val maxY = (atScale - 1f) * containerSize.height / 2f
        return Offset(candidate.x.coerceIn(-maxX, maxX), candidate.y.coerceIn(-maxY, maxY))
    }

    /** Zooms so that the picture point under [centroid] stays put, then pans. */
    fun zoomTo(requested: Float, centroid: Offset, pan: Offset = Offset.Zero) {
        val newScale = requested.coerceIn(1f, MAX_ZOOM)
        val center = Offset(containerSize.width / 2f, containerSize.height / 2f)
        val c = centroid - center
        offset = if (newScale == 1f) Offset.Zero else clamp(c - (c - offset) * (newScale / scale) + pan, newScale)
        scale = newScale
    }

    val request = remember(file.file) {
        ImageRequest.Builder(context).data(file.file).size(FULL_SIZE).crossfade(true).build()
    }
    Box(
        Modifier
            .fillMaxSize()
            .onSizeChanged { containerSize = it }
            .pointerInput(file.file) {
                detectTapGestures(onDoubleTap = { tap -> zoomTo(if (scale > 1f) 1f else DOUBLE_TAP_ZOOM, tap) })
            }
            .pointerInput(file.file) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.count { it.pressed }
                        if (pressed >= 2 || scale > 1f) {
                            val zoom = event.calculateZoom()
                            val pan = event.calculatePan()
                            val centroid = event.calculateCentroid()
                            if ((zoom != 1f || pan != Offset.Zero) && centroid.isSpecified) {
                                zoomTo(scale * zoom, centroid, pan)
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                            }
                        }
                    } while (event.changes.any { it.pressed })
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        SubcomposeAsyncImage(
            model = request,
            imageLoader = imageLoader,
            contentDescription = file.name,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationX = offset.x
                    translationY = offset.y
                },
            loading = { Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Color.White) } },
            error = {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("Cannot load the photo", color = Color.White)
                }
            },
        )
    }
}

/** A video: its preview frame with a play button; tapping it starts playback with system controls. */
@Composable
private fun VideoPage(file: MediaFile, imageLoader: ImageLoader, isCurrent: Boolean) {
    var playing by remember(file.file) { mutableStateOf(false) }
    LaunchedEffect(isCurrent) { if (!isCurrent) playing = false }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        if (playing) {
            AndroidView(
                factory = { ctx ->
                    VideoView(ctx).apply {
                        val controller = MediaController(ctx)
                        controller.setAnchorView(this)
                        setMediaController(controller)
                        setVideoURI(Uri.fromFile(file.file))
                        setOnPreparedListener { start() }
                    }
                },
                modifier = Modifier.fillMaxSize(),
                onRelease = { it.stopPlayback() },
            )
        } else {
            val context = LocalContext.current
            val request = remember(file.file) {
                ImageRequest.Builder(context).data(file.file).size(FULL_SIZE).videoFramePercent(0.1).build()
            }
            SubcomposeAsyncImage(
                model = request,
                imageLoader = imageLoader,
                contentDescription = file.name,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
                loading = { Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Color.White) } },
                error = {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("No frame preview", color = Color.White)
                    }
                },
            )
            IconButton(
                onClick = { playing = true },
                modifier = Modifier.size(88.dp).background(Color.Black.copy(alpha = 0.55f), CircleShape),
            ) {
                Icon(Icons.Default.PlayArrow, contentDescription = "Play", tint = Color.White, modifier = Modifier.size(60.dp))
            }
        }
    }
}

private const val MAX_ZOOM = 6f
private const val DOUBLE_TAP_ZOOM = 2.5f

/** Longer side requested from Coil for the full-screen picture; enough for zooming without risking OOM on 50 MP files. */
private const val FULL_SIZE = 2560
