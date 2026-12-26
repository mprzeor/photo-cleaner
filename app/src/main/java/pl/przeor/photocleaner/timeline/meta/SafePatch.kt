package pl.przeor.photocleaner.timeline.meta

import android.content.Context
import android.net.Uri
import androidx.core.net.toUri
import pl.przeor.photocleaner.di.MediaWrites
import pl.przeor.photocleaner.files.openExisting
import pl.przeor.photocleaner.timeline.io.ReplaceJournal
import pl.przeor.photocleaner.timeline.io.SafOps
import java.io.File
import java.io.IOException

/**
 * In-place writes to a document through the [PatchJournal], kept in the app's private storage (not
 * the cache, which the system may clear while a write is still unsettled).
 */
object SafePatch {
    private const val DIR = "pending-patches"

    private fun journal(context: Context): PatchJournal {
        val app = context.applicationContext
        return PatchJournal(File(app.noBackupFilesDir, DIR)) { target -> SafOps.isGone(app, target.toUri()) }
    }

    /** For the in-place writers: carries a write to the document [target] out with a record on disk. */
    fun applier(context: Context, target: Uri, name: String): PatchApplier = journal(context).applier(target.toString(), name)

    /** Settles an in-place write to [target] that was cut short (see [PatchJournal.finish]); throws when that is not possible yet. */
    fun finishPending(context: Context, target: Uri) = MediaWrites.exclusive {
        journal(context).finish(target.toString()) { open(context, target) }
    }

    /** Settles the in-place writes that were cut short by the app being killed. Call once at start, before reading the files. */
    fun recover(context: Context): List<ReplaceJournal.Recovered> = MediaWrites.exclusive {
        journal(context).recover { target -> open(context, target.toUri()) }
    }

    private fun open(context: Context, uri: Uri): RandomAccessTarget =
        context.contentResolver.openExisting(uri, "rw")?.asRandomAccessTarget() ?: throw IOException("Cannot open the file for writing")
}
