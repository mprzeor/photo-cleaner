package pl.przeor.photocleaner.timeline

import android.net.Uri
import androidx.annotation.StringRes
import pl.przeor.photocleaner.R
import pl.przeor.photocleaner.timeline.io.FileTimes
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
    /**
     * Subfolders the scan behind [items] could not list. Their files are not in [items], and the
     * screen says so for as long as this list is on it.
     */
    val unreadableFolders: Int = 0,
)

/**
 * What to say after an undo that put the date back, given what became of the file's modification
 * time ([fileTime]). The undo is a write, so the file is dated "now" unless the time it had
 * before could be put back – and Samsung Gallery dates videos by it. Where the app cannot set
 * file times at all, nothing was said after the change either.
 */
@StringRes
fun undoneMessage(fileTime: FileTimes.Result): Int = when (fileTime) {
    FileTimes.Result.UPDATED, FileTimes.Result.UNSUPPORTED_LOCATION -> R.string.undo_done
    FileTimes.Result.NO_PERMISSION -> R.string.undo_done_no_file_time
    FileTimes.Result.FAILED -> R.string.undo_done_file_time_failed
}

/** Why a change that was waiting for confirmation cannot go on with the list that is on screen now. */
enum class StalePending {
    /** Its file is not in the list: the scan could not confirm it – its subfolder could not be listed, or it is gone. */
    NOT_LISTED,

    /** Its file is listed, but not as the dialog shows it: with another date or zone, or as one that could not be read. */
    CHANGED,
}

/**
 * What stands in the way of the change waiting for confirmation, once the list on screen has
 * become [items]; null when it can go on (or there is none).
 *
 * The dialog is opened on a file as the list showed it then, which may be what an earlier scan
 * remembered. A scan that ends meanwhile can find that the file is not there, or read from it
 * another date than the dialog shows: confirmed all the same, the change would be written to a
 * file nobody has confirmed, or over a date nobody has seen. What the dialog does not show – the
 * size, the modification time – changes nothing here. A write that is already under way
 * ([saving]) is left to finish.
 */
fun PendingChange?.staleIn(items: List<MediaItem>, saving: Boolean): StalePending? {
    if (this == null || saving) return null
    val listed = items.firstOrNull { it.key == item.key } ?: return StalePending.NOT_LISTED
    val asShown = listed.takenAt == item.takenAt && listed.zoneOffset == item.zoneOffset && listed.metadataRead == item.metadataRead
    return if (asShown) null else StalePending.CHANGED
}
