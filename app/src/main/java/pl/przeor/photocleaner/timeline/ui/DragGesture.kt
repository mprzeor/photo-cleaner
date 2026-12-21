package pl.przeor.photocleaner.timeline.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.unit.IntSize
import pl.przeor.photocleaner.timeline.model.MediaItem
import pl.przeor.photocleaner.timeline.model.ZoneSource
import java.time.ZoneId

class DragCallbacks(
    /** Returns true when a drag starts at this position (there is a thumbnail under the finger). */
    val onLongPress: (Offset) -> Boolean,
    val onDrag: (Offset) -> Unit,
    val onDrop: () -> Unit,
    val onCancel: () -> Unit,
)

/**
 * Long-press-then-drag detector meant for the grid itself (not its cells), so the drag survives
 * the dragged cell being recycled while the grid auto-scrolls.
 *
 * The long press is awaited on the main pass, so a normal scroll (which consumes the moves)
 * cancels it. Once the drag has started, moves are consumed on the initial pass, before the
 * grid's own scrolling and the cells' click handlers see them.
 */
suspend fun PointerInputScope.detectTimelineDrag(callbacks: () -> DragCallbacks) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val longPress = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
        if (!callbacks().onLongPress(longPress.position)) return@awaitEachGesture
        var dropped = false
        try {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == longPress.id } ?: break
                if (change.changedToUpIgnoreConsumed()) {
                    change.consume()
                    dropped = true
                    break
                }
                if (change.positionChanged()) {
                    change.consume()
                    callbacks().onDrag(change.position)
                }
            }
        } finally {
            if (dropped) callbacks().onDrop() else callbacks().onCancel()
        }
    }
}

/** Observable state of the drag in progress (null [draggedItem] when idle). */
class DragState {
    var draggedItem by mutableStateOf<MediaItem?>(null)
        private set
    var pointer by mutableStateOf(Offset.Zero)
    var grabOffset by mutableStateOf(Offset.Zero)
        private set
    var cellSize by mutableStateOf(IntSize.Zero)
        private set
    var target by mutableStateOf<DropTarget?>(null)
    var newTime by mutableStateOf<Long?>(null)
    var newZone by mutableStateOf<ZoneId?>(null)
    var newZoneSource by mutableStateOf<ZoneSource?>(null)

    val draggedKey: String? get() = draggedItem?.key
    val isDragging: Boolean get() = draggedItem != null

    fun start(item: MediaItem, position: Offset, cell: CellBox) {
        draggedItem = item
        pointer = position
        grabOffset = Offset(position.x - cell.left, position.y - cell.top)
        cellSize = IntSize(cell.right - cell.left, cell.bottom - cell.top)
        target = null
        newTime = null
        newZone = null
        newZoneSource = null
    }

    fun clear() {
        draggedItem = null
        target = null
        newTime = null
        newZone = null
        newZoneSource = null
    }
}
