package pl.przeor.photocleaner.di

import android.content.ContentResolver
import android.database.Cursor
import android.net.Uri
import android.provider.DocumentsContract
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Lists what is in a folder: all of it, or not at all.
 *
 * A provider that has to fetch a folder first (a cloud drive) may answer at once with the part it
 * has so far and say that the rest is still loading, or with an error in place of the rows. Taken
 * for the whole folder, such an answer makes files look as if they were not there: they are
 * missing from the scan and from every search for a similar file, and nothing says so. An answer
 * that is still loading is therefore asked for again until it is complete, and one that comes
 * with an error is a failure, like a folder that cannot be listed at all.
 */
object FolderListing {
    /** How long to wait between two questions about a folder that is still loading. */
    const val RETRY_MS = 500L

    /** How long a folder may go on loading, counted from the first question about it, before listing it counts as failed. */
    const val MAX_WAIT_MS = 30_000L

    /** One answer of a provider: the [rows] it has, whether more are still [loading], and the [error] it reports, if any. */
    class Answer<T>(val rows: List<T>, val loading: Boolean = false, val error: String? = null)

    /**
     * The whole listing. [ask] is repeated, [RETRY_MS] apart, while its answer is still loading;
     * rows of an answer that is not the last are dropped, the next one has them again. Throws when
     * the provider reports an error, or is still loading [MAX_WAIT_MS] after the first question.
     *
     * The limit is on the time that has passed ([now], in milliseconds), not on the waiting alone:
     * a provider that takes seconds over each answer would otherwise be asked some sixty times,
     * and keep a scan on one folder for minutes. A question is not cut short, though – nothing
     * interrupts a provider that is busy with one – and an answer that is whole is taken however
     * long it took.
     *
     * [checkActive] runs before each question and before each wait, and stops the listing by
     * throwing, e.g. to honour cancellation. Before each question too: a scan that was cancelled
     * during a wait must not go on to ask a provider that may take its time to answer.
     * [sleep] does the waiting.
     */
    fun <T> whole(
        ask: () -> Answer<T>,
        checkActive: () -> Unit = {},
        sleep: (Long) -> Unit = { Thread.sleep(it) },
        now: () -> Long = { TimeUnit.NANOSECONDS.toMillis(System.nanoTime()) },
    ): List<T> {
        val firstAskedAt = now()
        while (true) {
            checkActive()
            val answer = ask()
            if (answer.error != null) throw IOException("The folder could not be listed: ${answer.error}")
            if (!answer.loading) return answer.rows
            if (now() - firstAskedAt >= MAX_WAIT_MS) throw IOException("The folder is still loading its contents")
            checkActive()
            sleep(RETRY_MS)
        }
    }

    /**
     * What [resolver] answers when asked for the children at [childrenUri], a URI from
     * [DocumentsContract.buildChildDocumentsUriUsingTree]; [row] reads one of them, or returns
     * null to leave it out.
     */
    fun <T : Any> ask(resolver: ContentResolver, childrenUri: Uri, projection: Array<String>, row: (Cursor) -> T?): Answer<T> {
        val cursor = resolver.query(childrenUri, projection, null, null, null) ?: throw IOException("Cannot read the folder contents")
        return cursor.use {
            val rows = ArrayList<T>()
            while (it.moveToNext()) row(it)?.let(rows::add)
            val extras = it.extras
            Answer(rows, extras?.getBoolean(DocumentsContract.EXTRA_LOADING) == true, extras?.getString(DocumentsContract.EXTRA_ERROR))
        }
    }
}
