package pl.przeor.photocleaner.timeline

import android.net.Uri
import pl.przeor.photocleaner.timeline.meta.DateWriter
import pl.przeor.photocleaner.timeline.model.MediaItem
import pl.przeor.photocleaner.timeline.model.ZoneInfo
import pl.przeor.photocleaner.timeline.model.ZoneResolver
import pl.przeor.photocleaner.timeline.model.ZoneSource
import pl.przeor.photocleaner.timeline.scan.FolderScanner
import java.time.ZoneId

/** A one-off message for the snackbar; [undoToken] adds an "Undo" action for the change it reports. */
data class UiMessage(val text: String, val undoToken: Long? = null)

data class ScanProgress(val phase: FolderScanner.Phase, val done: Int, val total: Int)

/** A date change the user has dragged into place but not yet confirmed. */
data class PendingChange(
    val item: MediaItem,
    /** Proposed instant; the dialog may still adjust its minutes. */
    val newTime: Long,
    /** Zone the new local time is shown in and written with (EXIF `OffsetTime*`, QuickTime date offset). */
    val zone: ZoneId,
    val zoneSource: ZoneSource,
    val support: DateWriter.Support,
    /** Zone the file's current date is shown in on the timeline. */
    val currentZone: ZoneInfo,
    /** True when the proposed date was read from the file name (long-press on an undated file). */
    val fromFileName: Boolean = false,
) {
    /**
     * True when the file cannot hold [zone] and will be shown in one borrowed from the files
     * around its new date: [newTime] and [zone] then stand only together, and a change of the
     * time of day settles both again.
     */
    val borrowsZone: Boolean get() = item.borrowsZone
}

data class UiState(
    val folderUri: Uri? = null,
    val folderName: String = "",
    /** Non-null while a scan is running. */
    val scan: ScanProgress? = null,
    val items: List<MediaItem> = emptyList(),
    /** Display zone of every item in [items]; rebuilt whenever they change. */
    val zones: ZoneResolver = ZoneResolver.empty(ZoneId.systemDefault()),
    val error: String? = null,
    val pending: PendingChange? = null,
    val saving: Boolean = false,
    val showOnlyUndated: Boolean = false,
    val newestFirst: Boolean = false,
    /** Whether the app may set file modification times ("all files access"). */
    val fileTimeAccess: Boolean = false,
    /** Key of the file whose details dialog is open. */
    val detailsKey: String? = null,
    /** Name of the file whose last date change can still be undone. */
    val undoName: String? = null,
)
