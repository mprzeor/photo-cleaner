package pl.przeor.photocleaner.geo

import android.content.Context
import android.net.Uri
import androidx.core.net.toUri
import pl.przeor.photocleaner.di.MediaWrites
import pl.przeor.photocleaner.di.RecoveredFiles
import pl.przeor.photocleaner.files.openExisting
import pl.przeor.photocleaner.geo.meta.RandomAccessTarget
import pl.przeor.photocleaner.geo.meta.asRandomAccessTarget
import pl.przeor.photocleaner.geo.safety.BackupStore
import pl.przeor.photocleaner.geo.safety.SafeWriter
import pl.przeor.photocleaner.timeline.io.SafOps
import java.io.File
import java.io.IOException

/**
 * Where Geo keeps the copies that take its writes back, and what everything else in the app that
 * writes to a file does about them first.
 */
object GeoBackups {
    private const val DIR = "write-backups"

    // Not under cacheDir: the system may clear that at any time, and these copies are the safety net.
    // Not under filesDir either: that is included in cloud backups, and these are the user's photos.
    fun store(context: Context): BackupStore = BackupStore(File(context.applicationContext.noBackupFilesDir, DIR))

    /**
     * The writer over [store]. A copy it cannot put back any more – the file has been replaced by
     * another one or deleted, or the copy is damaged – goes to the shared storage (see
     * [RecoveredFiles]), where the user reaches it. Whether a file that will not open was deleted
     * is judged as the Timeline part judges it ([SafOps.isGone]): only on the word of its
     * provider, with the folder it was in there to see.
     */
    fun writer(context: Context, store: BackupStore = store(context)): SafeWriter {
        val app = context.applicationContext
        return SafeWriter(
            store,
            setAside = { name, copy -> RecoveredFiles.keep(app, name, copy) },
            isGone = { target -> SafOps.isGone(app, target.toUri()) },
        )
    }

    /**
     * Puts [target] back as it was before a Geo write to it that could neither be finished nor
     * taken back at the time. The copy for it is still armed, and the next start would restore it
     * over whatever is written to the file until then – so this comes first. Throws, and nothing
     * must be written, when the file cannot be put back just now. Does nothing, and does not open
     * the file, when there is no such write.
     */
    fun finishPending(context: Context, target: Uri) = MediaWrites.exclusive {
        val writer = writer(context)
        val uri = target.toString()
        if (writer.hasUnfinished(uri)) open(context, target).use { writer.finishUnfinished(it, uri) }
    }

    /** One read/write descriptor serves the safety copy, the write and the read-back. */
    fun open(context: Context, uri: Uri): RandomAccessTarget =
        context.contentResolver.openExisting(uri, "rw")?.asRandomAccessTarget()
            ?: throw IOException("Cannot open the file for writing")
}
