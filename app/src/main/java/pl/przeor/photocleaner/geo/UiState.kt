package pl.przeor.photocleaner.geo

import pl.przeor.photocleaner.files.FileTimes
import pl.przeor.photocleaner.geo.model.GpsData
import pl.przeor.photocleaner.geo.model.MediaFile
import pl.przeor.photocleaner.geo.scan.CandidateFinder
import pl.przeor.photocleaner.geo.scan.FolderScanner
import java.io.File

/**
 * What a result line adds about the file's modification time: [note] when the app set out to
 * give the file back the time it had and could not, nothing otherwise. [result] is what became
 * of the attempt (see [FixOperations.Written.fileTime]); null when there was none.
 */
internal fun fileTimeNote(result: FileTimes.Result?, note: String): String =
    if (result == null || result == FileTimes.Result.UPDATED) "" else note

data class Summary(
    val files: Int = 0,          // media files in the folder and its subfolders
    val subfolders: Int = 0,     // subfolders that were searched
    val unreadableFolders: Int = 0, // subfolders that could not be listed
    val unread: Int = 0,         // files whose metadata could not be read: left out, as nobody knows whether they have a position
    val withoutGps: Int = 0,     // of which without a usable position (missing or 0, 0): the files to fix
    val unsupported: Int = 0,    // skipped automatically: format cannot be written
    val fixed: Int = 0,          // files that received a position
    val manual: Int = 0,         // of which set by hand on the map
    val skipped: Int = 0,
    val unmatched: Int = 0,      // files shown without any proposal (only the map or Skip was possible)
    val analysed: Int = 0,       // files with a visual signature (preview could be decoded)
    val embedded: Int = 0,       // of which with a neural embedding (model loaded and ran)
    val semanticModel: Boolean = false, // the neural model was available during the scan
)

sealed interface UiState {
    data class Idle(
        val folder: File?,
        val error: String? = null,
        /** What the app had to report on its own, e.g. that an interrupted write was rolled back. */
        val notice: String? = null,
        val diagnosing: Boolean = false,
        val diagnostics: String? = null,
    ) : UiState

    data class Scanning(
        val folder: File,
        val done: Int,
        val total: Int,
        /** Reading metadata first, then analysing how every file looks. */
        val phase: FolderScanner.Phase = FolderScanner.Phase.METADATA,
    ) : UiState

    data class Review(
        val folder: File,
        /** The file that lacks a GPS position. */
        val target: MediaFile,
        /** Two independent lists of up to four proposed source files each: by name/time and by looks. Both may be empty. */
        val proposals: CandidateFinder.Proposals<MediaFile>,
        /** Index into `proposals.all` of the one the user picked (0 when there are none). */
        val selected: Int,
        val position: Int,
        val total: Int,
        /** The position last set by hand in this session: the map opens there when no proposal suggests a place. */
        val lastManualLocation: GpsData? = null,
        val busy: Boolean = false,
        val error: String? = null,
        val lastResult: String? = null,
        /** [lastResult] reports a write that can still be taken back. */
        val canUndo: Boolean = false,
    ) : UiState {
        /** The selected proposal, or null when the file has none. */
        val selectedProposal: CandidateFinder.Candidate<MediaFile>? get() = proposals.all.getOrNull(selected)

        /** The file a Match copies the position from. */
        val source: MediaFile? get() = selectedProposal?.file
    }

    data class Done(
        val folder: File,
        val summary: Summary,
        val lastResult: String? = null,
        /** [lastResult] reports a write that can still be taken back. */
        val canUndo: Boolean = false,
        /** An undo is running. */
        val busy: Boolean = false,
        val error: String? = null,
    ) : UiState
}
