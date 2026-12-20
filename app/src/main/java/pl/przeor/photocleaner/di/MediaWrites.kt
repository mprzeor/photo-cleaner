package pl.przeor.photocleaner.di

/**
 * One writer at a time. Geo and Timeline change the same photos and videos, each with its own
 * safeguards. As separate apps they could get in each other's way no more than any two apps can;
 * in one app a write started in one function must not run into a write, an undo or a start-up
 * repair of the other on the same file. Everything that changes a media file goes through here.
 *
 * Writes are short and never run on the main thread, so one lock for all files is enough. It is
 * re-entrant: a write that completes an earlier save on its way takes it only once.
 */
object MediaWrites {
    private val lock = Any()

    fun <T> exclusive(block: () -> T): T = synchronized(lock) { block() }
}
