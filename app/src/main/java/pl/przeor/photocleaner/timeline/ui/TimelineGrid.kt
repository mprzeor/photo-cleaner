package pl.przeor.photocleaner.timeline.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import pl.przeor.photocleaner.R
import pl.przeor.photocleaner.timeline.model.MediaItem
import pl.przeor.photocleaner.timeline.model.ZoneResolver
import pl.przeor.photocleaner.timeline.model.ZoneSource
import java.time.ZoneId
import kotlin.math.roundToInt

/**
 * The timeline: a grid of thumbnails grouped under month and day headers. Long-press a thumbnail
 * and drag it onto a day header or between other files; dropping reports the resulting time (and
 * the zone it is expressed in) via [onRequestDateChange]; the caller asks for confirmation before
 * anything is written. Releasing an undated file without a drop target (e.g. a plain long press)
 * reports [onRequestNameDate] so the date embedded in its file name can be offered instead.
 * A fast-scroll thumb on the right edge appears while scrolling.
 *
 * [items] are the files shown; [zones] knows every file of the folder. The zone for a file-name
 * date is borrowed from the nearest file of the whole folder that has one (see [zoneForNameDate]):
 * among the files left by the "undated only" filter none carries a zone of its own.
 */
@Composable
fun TimelineGrid(
    items: List<MediaItem>,
    zones: ZoneResolver,
    newestFirst: Boolean,
    onRequestDateChange: (key: String, newTime: Long, zone: ZoneId, zoneSource: ZoneSource) -> Unit,
    onRequestNameDate: (key: String, zone: ZoneId, zoneSource: ZoneSource) -> Unit,
    onOpen: (MediaItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    val entries = remember(items, newestFirst, zones) { buildEntries(items, newestFirst, zones) }
    val entriesByKey = remember(entries) { entries.associateBy { it.key } }
    val gridState = rememberLazyGridState()
    val dragState = remember { DragState() }
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    var gridSize by remember { mutableStateOf(IntSize.Zero) }

    val controller = remember(entriesByKey, newestFirst, zones) {
        DragController(gridState, dragState, entriesByKey, newestFirst, zones)
    }
    val currentController by rememberUpdatedState(controller)
    val currentOnRequest by rememberUpdatedState(onRequestDateChange)
    val currentOnNameDate by rememberUpdatedState(onRequestNameDate)
    val currentZones by rememberUpdatedState(zones)

    val callbacks = remember {
        DragCallbacks(
            onLongPress = { position ->
                val started = currentController.startDrag(position)
                if (started) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                started
            },
            onDrag = { position -> currentController.moveTo(position) },
            onDrop = {
                val item = dragState.draggedItem
                val time = dragState.newTime
                val zone = dragState.newZone
                val zoneSource = dragState.newZoneSource
                dragState.clear()
                if (item != null) {
                    if (time != null && zone != null && zoneSource != null) {
                        currentOnRequest(item.key, time, zone, zoneSource)
                    } else if (!item.hasMetadataDate) {
                        // Released in place (or nowhere in particular): offer the date from the file name,
                        // read in the zone of the nearest file that has one.
                        val info = zoneForNameDate(currentZones, item.timelineTime)
                        currentOnNameDate(item.key, info.zone, info.source)
                    }
                }
            },
            onCancel = { dragState.clear() },
        )
    }

    // Auto-scroll while the finger is near the top or bottom edge.
    LaunchedEffect(dragState.isDragging) {
        if (!dragState.isDragging) return@LaunchedEffect
        val edge = with(density) { 80.dp.toPx() }
        val maxStep = with(density) { 16.dp.toPx() }
        while (isActive) {
            val height = gridSize.height.toFloat()
            val y = dragState.pointer.y
            val step = when {
                height <= 0f -> 0f
                y < edge -> -((edge - y) / edge).coerceIn(0f, 1f) * maxStep
                y > height - edge -> ((y - (height - edge)) / edge).coerceIn(0f, 1f) * maxStep
                else -> 0f
            }
            if (step != 0f) {
                gridState.scrollBy(step)
                currentController.refreshTarget()
            }
            delay(16)
        }
    }

    // Label for the fast-scroll bubble: the day (or month) the item at this index belongs to.
    val labelForIndex: (Int) -> String? = remember(entries) {
        { index ->
            if (entries.isEmpty()) {
                null
            } else {
                var i = index.coerceIn(0, entries.lastIndex)
                var label: String? = null
                while (i >= 0 && label == null) {
                    when (val entry = entries[i]) {
                        is TimelineEntry.Day -> label = Formats.shortDay(entry.date)
                        is TimelineEntry.Month -> label = entry.title
                        is TimelineEntry.Media -> i--
                    }
                }
                label
            }
        }
    }

    Box(modifier) {
        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 96.dp),
            state = gridState,
            modifier = Modifier
                .fillMaxSize()
                .onSizeChanged { gridSize = it }
                .pointerInput(Unit) { detectTimelineDrag { callbacks } },
            verticalArrangement = Arrangement.spacedBy(3.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            userScrollEnabled = !dragState.isDragging,
        ) {
            items(
                items = entries,
                key = { it.key },
                span = { entry -> if (entry is TimelineEntry.Media) GridItemSpan(1) else GridItemSpan(maxLineSpan) },
                contentType = { entry ->
                    when (entry) {
                        is TimelineEntry.Media -> "media"
                        is TimelineEntry.Day -> "day"
                        is TimelineEntry.Month -> "month"
                    }
                },
            ) { entry ->
                when (entry) {
                    is TimelineEntry.Month -> MonthHeader(entry, highlighted = dragState.target.isHeader(entry.key))
                    is TimelineEntry.Day -> DayHeader(entry, highlighted = dragState.target.isHeader(entry.key))
                    is TimelineEntry.Media -> MediaCell(
                        entry = entry,
                        isDragged = dragState.draggedKey == entry.key,
                        insertAfter = (dragState.target as? DropTarget.BesideItem)?.takeIf { it.key == entry.key }?.after,
                        onClick = { onOpen(entry.item) },
                    )
                }
            }
            item(key = "bottom-spacer", span = { GridItemSpan(maxLineSpan) }) {
                Spacer(Modifier.height(120.dp))
            }
        }
        FastScroller(gridState = gridState, enabled = !dragState.isDragging, labelForIndex = labelForIndex)
        DragOverlay(dragState)
    }
}

private fun DropTarget?.isHeader(key: String): Boolean = this is DropTarget.OnHeader && this.key == key

/** Hit-testing and target resolution for the drag, against the grid's current layout. */
private class DragController(
    private val gridState: LazyGridState,
    private val drag: DragState,
    private val entriesByKey: Map<String, TimelineEntry>,
    private val newestFirst: Boolean,
    private val zones: ZoneResolver,
) {
    private fun cells(): List<CellBox> = gridState.layoutInfo.visibleItemsInfo.map {
        CellBox(it.key.toString(), it.offset.x, it.offset.y, it.offset.x + it.size.width, it.offset.y + it.size.height)
    }

    private fun kindOf(key: String): CellKind? = when (entriesByKey[key]) {
        is TimelineEntry.Media -> CellKind.MEDIA
        is TimelineEntry.Day, is TimelineEntry.Month -> CellKind.HEADER
        null -> null
    }

    fun startDrag(position: Offset): Boolean {
        val x = position.x.roundToInt()
        val y = position.y.roundToInt()
        val cell = cells().firstOrNull { it.contains(x, y) } ?: return false
        val media = entriesByKey[cell.key] as? TimelineEntry.Media ?: return false
        drag.start(media.item, position, cell)
        refreshTarget()
        return true
    }

    fun moveTo(position: Offset) {
        drag.pointer = position
        refreshTarget()
    }

    fun refreshTarget() {
        val dragged = drag.draggedItem ?: return
        val pointer = drag.pointer
        val target = findDropTarget(cells(), pointer.x.roundToInt(), pointer.y.roundToInt(), dragged.key, ::kindOf)
        drag.target = target
        var time: Long? = null
        var zone: ZoneId? = null
        var zoneSource: ZoneSource? = null
        when (target) {
            null -> Unit
            is DropTarget.BesideItem -> {
                val other = (entriesByKey[target.key] as? TimelineEntry.Media)?.item
                if (other != null) {
                    val newTime = timeBeside(other.timelineTime, target.after, newestFirst)
                    // Copying the neighbour's date copies the zone it is shown in, so the two stay together.
                    // A zone-less video cannot store that zone; it will borrow one from the photos around
                    // its new position, so predict that instead.
                    val shown = if (dragged.borrowsZone) zones.inferAt(newTime) else zoneForNeighbour(zones.zoneOf(other.key))
                    time = newTime
                    zone = shown.zone
                    zoneSource = shown.source
                }
            }
            is DropTarget.OnHeader -> {
                // Moving to another day keeps the time of day the file is shown with.
                val own = zones.zoneOf(dragged.key)
                val header = entriesByKey[target.key]
                val timeIn: ((ZoneId) -> Long)? = when (header) {
                    is TimelineEntry.Day -> { toZone -> timeOnDay(dragged.timelineTime, header.date, own.zone, toZone) }
                    is TimelineEntry.Month -> { toZone -> timeInMonth(dragged.timelineTime, header.month, own.zone, toZone) }
                    else -> null
                }
                if (timeIn != null) {
                    // A video without a zone is shown in the zone of the files around where it
                    // lands, which is asked at the instant that will be written, not at a first guess.
                    val (landed, shown) = if (dragged.borrowsZone) settleBorrowedZone(zones, own.zone, timeIn) else timeIn(own.zone) to own
                    time = landed
                    zone = shown.zone
                    zoneSource = shown.source
                }
            }
        }
        drag.newTime = time
        drag.newZone = zone
        drag.newZoneSource = zoneSource
    }
}

@Composable
private fun MonthHeader(entry: TimelineEntry.Month, highlighted: Boolean) {
    val background = if (highlighted) MaterialTheme.colorScheme.primaryContainer else Color.Transparent
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(background, RoundedCornerShape(6.dp))
            .padding(start = 6.dp, end = 10.dp, top = 18.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = entry.title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = entry.count.toString(),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun DayHeader(entry: TimelineEntry.Day, highlighted: Boolean) {
    val background = if (highlighted) MaterialTheme.colorScheme.primaryContainer else Color.Transparent
    val axis = MaterialTheme.colorScheme.primary
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(background, RoundedCornerShape(6.dp))
            .padding(vertical = 6.dp, horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Canvas(Modifier.size(20.dp)) {
            drawLine(
                color = axis.copy(alpha = 0.45f),
                start = Offset(size.width / 2f, 0f),
                end = Offset(size.width / 2f, size.height),
                strokeWidth = 2.dp.toPx(),
            )
            drawCircle(color = axis, radius = 5.dp.toPx(), center = center)
        }
        Spacer(Modifier.width(8.dp))
        Text(
            text = entry.title,
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = entry.count.toString(),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (entry.undated > 0) {
            Text(
                text = " · " + stringResource(R.string.day_undated, entry.undated),
                style = MaterialTheme.typography.labelMedium,
                color = UndatedRed,
            )
        }
    }
}

@Composable
private fun MediaCell(
    entry: TimelineEntry.Media,
    isDragged: Boolean,
    /** null = not a drop target; false = insert before this cell (left bar); true = after (right bar). */
    insertAfter: Boolean?,
    onClick: () -> Unit,
) {
    val item = entry.item
    val shape = RoundedCornerShape(6.dp)
    val accent = MaterialTheme.colorScheme.primary
    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .clip(shape)
            .clickable(onClick = onClick)
            .alpha(if (isDragged) 0.3f else 1f)
            .drawWithContent {
                drawContent()
                if (insertAfter != null) {
                    val barWidth = 5.dp.toPx()
                    drawRect(
                        color = accent,
                        topLeft = Offset(if (insertAfter) size.width - barWidth else 0f, 0f),
                        size = Size(barWidth, size.height),
                    )
                }
            },
    ) {
        Thumbnail(item, Modifier.fillMaxSize())
        // Red frame: no capture date in the metadata. Blue frame: not taken with a Samsung Galaxy
        // (drawn inside the red one when both apply).
        if (!item.hasMetadataDate) Box(Modifier.fillMaxSize().border(3.dp, UndatedRed, shape))
        if (!item.fromSamsungGalaxy) {
            Box(Modifier.fillMaxSize().padding(if (item.hasMetadataDate) 0.dp else 3.dp).border(3.dp, ForeignBlue, shape))
        }
        if (!item.hasMetadataDate) {
            Icon(
                imageVector = Icons.Default.Warning,
                contentDescription = stringResource(R.string.undated),
                tint = UndatedRed,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(5.dp)
                    .size(16.dp),
            )
        }
        if (item.isVideo) {
            Icon(
                imageVector = Icons.Default.PlayArrow,
                contentDescription = stringResource(R.string.video),
                tint = Color.White,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp)
                    .size(18.dp)
                    .background(Color.Black.copy(alpha = 0.45f), CircleShape),
            )
        }
        Text(
            text = entry.timeLabel,
            color = Color.White,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(4.dp)
                .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(4.dp))
                .padding(horizontal = 4.dp, vertical = 1.dp),
        )
    }
}

/** The thumbnail following the finger plus a chip with the date it would get. */
@Composable
private fun DragOverlay(drag: DragState) {
    val item = drag.draggedItem ?: return
    val density = LocalDensity.current
    val sizeDp = with(density) { DpSize(drag.cellSize.width.toDp(), drag.cellSize.height.toDp()) }
    val cardShape = RoundedCornerShape(6.dp)
    Box(
        modifier = Modifier
            .offset {
                IntOffset(
                    (drag.pointer.x - drag.grabOffset.x).roundToInt(),
                    (drag.pointer.y - drag.grabOffset.y).roundToInt(),
                )
            }
            .size(sizeDp)
            .graphicsLayer {
                scaleX = 1.08f
                scaleY = 1.08f
                shadowElevation = 16.dp.toPx()
                shape = cardShape
                clip = true
            },
    ) {
        Thumbnail(item, Modifier.fillMaxSize())
        if (!item.hasMetadataDate) Box(Modifier.fillMaxSize().border(3.dp, UndatedRed, cardShape))
        if (!item.fromSamsungGalaxy) {
            Box(Modifier.fillMaxSize().padding(if (item.hasMetadataDate) 0.dp else 3.dp).border(3.dp, ForeignBlue, cardShape))
        }
    }

    val newTime = drag.newTime
    val label = if (newTime != null) {
        val zone = drag.newZone ?: ZoneId.systemDefault()
        val base = Formats.dateTime(newTime, zone)
        if (drag.newZoneSource != null && drag.newZoneSource != ZoneSource.DEVICE) "$base (${Formats.zoneLabel(zone, newTime)})" else base
    } else if (!item.hasMetadataDate && item.nameDate != null) {
        stringResource(R.string.drop_hint_name_date)
    } else {
        stringResource(R.string.drop_hint)
    }
    Surface(
        modifier = Modifier.offset {
            IntOffset(
                (drag.pointer.x - drag.grabOffset.x).roundToInt().coerceAtLeast(0),
                (drag.pointer.y - drag.grabOffset.y - 48.dp.toPx()).roundToInt().coerceAtLeast(0),
            )
        },
        shape = RoundedCornerShape(8.dp),
        color = if (newTime != null) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
        tonalElevation = 3.dp,
        shadowElevation = 6.dp,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
        )
    }
}

private val THUMB_WIDTH = 36.dp
private val THUMB_HEIGHT = 56.dp

/**
 * Fast-scroll thumb on the right edge. It fades in while the list scrolls and can then be dragged
 * to jump through the list; a bubble next to it shows the day under the thumb. Only the thumb
 * itself takes touches, so the rest of the grid stays interactive.
 */
@Composable
private fun BoxScope.FastScroller(
    gridState: LazyGridState,
    enabled: Boolean,
    labelForIndex: (Int) -> String?,
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val thumbHeightPx = with(density) { THUMB_HEIGHT.toPx() }
    var trackHeightPx by remember { mutableIntStateOf(0) }
    var dragging by remember { mutableStateOf(false) }
    var dragThumbY by remember { mutableFloatStateOf(0f) }
    var bubbleLabel by remember { mutableStateOf<String?>(null) }

    val layoutInfo = gridState.layoutInfo
    val total = layoutInfo.totalItemsCount
    val visibleCount = layoutInfo.visibleItemsInfo.size
    val scrollableItems = (total - visibleCount).coerceAtLeast(1)
    val travel = (trackHeightPx - thumbHeightPx).coerceAtLeast(0f)
    val canScroll = enabled && total > visibleCount && travel > 0f

    var visible by remember { mutableStateOf(false) }
    val scrolling = gridState.isScrollInProgress
    LaunchedEffect(scrolling, dragging) {
        if (scrolling || dragging) {
            visible = true
        } else {
            delay(1500)
            visible = false
        }
    }
    val alpha by animateFloatAsState(targetValue = if (visible && canScroll) 1f else 0f, label = "fastScrollerAlpha")

    val restingThumbY = (gridState.firstVisibleItemIndex.toFloat() / scrollableItems).coerceIn(0f, 1f) * travel
    val thumbY = if (dragging) dragThumbY else restingThumbY
    val currentThumbY by rememberUpdatedState(thumbY)
    val currentTravel by rememberUpdatedState(travel)
    val currentScrollable by rememberUpdatedState(scrollableItems)
    val currentTotal by rememberUpdatedState(total)
    val currentLabel by rememberUpdatedState(labelForIndex)

    // Measures the available track height even while hidden.
    Box(Modifier.matchParentSize().onSizeChanged { trackHeightPx = it.height })

    if (alpha <= 0f) return

    if (dragging && bubbleLabel != null) {
        Surface(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .offset {
                    IntOffset(
                        -(THUMB_WIDTH + 8.dp).roundToPx(),
                        (thumbY + thumbHeightPx / 2f - 22.dp.toPx()).roundToInt().coerceAtLeast(0),
                    )
                },
            shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.primaryContainer,
            shadowElevation = 4.dp,
        ) {
            Text(
                text = bubbleLabel.orEmpty(),
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            )
        }
    }

    val description = stringResource(R.string.fast_scroll)
    Box(
        modifier = Modifier
            .align(Alignment.TopEnd)
            .offset { IntOffset(0, thumbY.roundToInt()) }
            .size(width = THUMB_WIDTH, height = THUMB_HEIGHT)
            .alpha(alpha)
            .semantics { contentDescription = description }
            .pointerInput(Unit) {
                detectVerticalDragGestures(
                    onDragStart = {
                        dragging = true
                        dragThumbY = currentThumbY
                    },
                    onDragEnd = {
                        dragging = false
                        bubbleLabel = null
                    },
                    onDragCancel = {
                        dragging = false
                        bubbleLabel = null
                    },
                    onVerticalDrag = { change, delta ->
                        change.consume()
                        dragThumbY = (dragThumbY + delta).coerceIn(0f, currentTravel)
                        val fraction = if (currentTravel > 0f) dragThumbY / currentTravel else 0f
                        val index = (fraction * currentScrollable).roundToInt().coerceIn(0, (currentTotal - 1).coerceAtLeast(0))
                        bubbleLabel = currentLabel(index)
                        scope.launch { gridState.scrollToItem(index) }
                    },
                )
            },
        contentAlignment = Alignment.CenterEnd,
    ) {
        Box(
            Modifier
                .padding(end = 3.dp)
                .size(width = if (dragging) 10.dp else 6.dp, height = THUMB_HEIGHT - 8.dp)
                .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(5.dp)),
        )
    }
}
