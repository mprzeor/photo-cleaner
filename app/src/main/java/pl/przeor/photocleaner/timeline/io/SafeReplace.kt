package pl.przeor.photocleaner.timeline.io

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import androidx.core.net.toUri
import pl.przeor.photocleaner.di.MediaWrites
import pl.przeor.photocleaner.di.RecoveredFiles
import java.io.File
import java.io.InputStream

/**
 * Whole-file replacement of a document through the [ReplaceJournal], kept in the app's private
 * storage (not the cache, which the system may clear while a write is still pending).
 */
object SafeReplace {
    private const val DIR = "pending-writes"

    private fun journal(context: Context): ReplaceJournal {
        val app = context.applicationContext
        return ReplaceJournal(File(app.noBackupFilesDir, DIR), SafSink(app), rescue = { name, data -> RecoveredFiles.keep(app, name, data) })
    }

    /** A private file to build the replacement content in; pass it to [commit], or delete it when giving up. */
    fun newWorkFile(context: Context): File = journal(context).newWorkFile()

    /**
     * Replaces the content of [target] with [content] (from [newWorkFile]); an interrupted write is
     * finished by [recover]. [replaces] is the [ContentDigest] of what [target] holds now.
     */
    fun commit(context: Context, target: Uri, name: String, content: File, replaces: ByteArray) = MediaWrites.exclusive {
        journal(context).commit(target.toString(), name, content, replaces)
    }

    /**
     * Completes an earlier save of [target] that could not be finished (see [ReplaceJournal.finish]).
     * Everything in the app that is about to write to a document calls this first; it throws when
     * that save still cannot be completed.
     */
    fun finishPending(context: Context, target: Uri) = MediaWrites.exclusive { journal(context).finish(target.toString()) }

    /** Finishes writes that were interrupted by the app being killed. Call once at start, before reading the files. */
    fun recover(context: Context): List<ReplaceJournal.Recovered> = MediaWrites.exclusive { journal(context).recover() }

    private class SafSink(private val context: Context) : ReplaceJournal.Sink {
        private val resolver: ContentResolver = context.contentResolver

        override fun write(target: String, source: File) = SafOps.writeFromFile(resolver, target.toUri(), source)

        override fun matches(target: String, expected: File): Boolean = SafOps.sameContent(resolver, target.toUri(), expected)

        override fun <T> read(target: String, read: (InputStream) -> T): T = SafOps.readExact(resolver, target.toUri(), read)

        override fun isGone(target: String): Boolean = SafOps.isGone(context, target.toUri())
    }
}
