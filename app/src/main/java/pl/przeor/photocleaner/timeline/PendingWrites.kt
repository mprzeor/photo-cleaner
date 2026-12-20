package pl.przeor.photocleaner.timeline

import android.content.Context
import android.net.Uri
import android.util.Log
import pl.przeor.photocleaner.di.MediaWrites
import pl.przeor.photocleaner.geo.GeoBackups
import pl.przeor.photocleaner.timeline.io.ReplaceJournal
import pl.przeor.photocleaner.timeline.io.SafeReplace
import pl.przeor.photocleaner.timeline.meta.SafePatch

/**
 * What the app could not finish on a document. From Timeline: a whole-file save that failed twice
 * (see [SafeReplace]) or an in-place write that was cut short ([SafePatch]). From Geo: a write of
 * a position that failed and could not be taken back at the time ([GeoBackups]). Until it is
 * settled the document may be incomplete or say two things at once, and settling it later would
 * run over whatever was written in the meantime.
 */
object PendingWrites {
    /**
     * Settles what is unfinished on [target], whichever part of the app left it and whichever
     * picked folder it was written through. Everything that is about to write to a document –
     * Timeline and Geo, a write and an undo alike – calls this first; it throws, and nothing must
     * be written, when the document cannot be put right just now.
     */
    fun finish(context: Context, target: Uri) = MediaWrites.exclusive {
        SafeReplace.finishPending(context, target)
        SafePatch.finishPending(context, target)
        GeoBackups.finishPending(context, target)
    }

    /**
     * Settles everything Timeline left unfinished (Geo does the same for its own, see
     * `FixOperations.recover`). Call once at start, before any file is read. Never throws: one
     * journal that cannot be read must not keep the other from being settled.
     */
    fun recover(context: Context): List<ReplaceJournal.Recovered> = MediaWrites.exclusive {
        val saves = runCatching { SafeReplace.recover(context) }
            .onFailure { Log.e(TAG, "Recovery of interrupted saves failed", it) }
            .getOrDefault(emptyList())
        val patches = runCatching { SafePatch.recover(context) }
            .onFailure { Log.e(TAG, "Recovery of interrupted in-place writes failed", it) }
            .getOrDefault(emptyList())
        saves + patches
    }

    private const val TAG = "PendingWrites"
}
