package pl.przeor.photocleaner.di

import java.util.concurrent.atomic.AtomicLong

/**
 * One writer at a time. Geo and Timeline change the same photos and videos, each with its own
 * safeguards. As separate apps they could get in each other's way no more than any two apps can;
 * in one app a write started in one function must not run into a write, an undo or a start-up
 * repair of the other on the same file. Everything that changes a media file goes through here.
 *
 * Writes are short and never run on the main thread, so one lock for all files is enough. It is
 * re-entrant: a write that completes an earlier save on its way takes it only once.
 *
 * Scans do not write, but they keep what they read – in a list on screen, in a cache for the
 * next scan. A file read while it is being written is half of one thing and half of another, so
 * what a scan reads from a file goes through [reading].
 */
object MediaWrites {
    private val lock = Any()

    /** How many writes have begun. Only ever changed with [lock] held. */
    private val begun = AtomicLong()

    fun <T> exclusive(block: () -> T): T = synchronized(lock) {
        begun.incrementAndGet()
        block()
    }

    /**
     * Runs [read] – something read from a media file that will be kept – so that no write went
     * on while it ran. It first waits for a write that is under way. The read itself runs with
     * nothing held, as scans read many files at once and a write must not wait for them; when a
     * write began meanwhile, whatever the read gave, or threw, is dropped and it is done again.
     * A read that keeps being overtaken is finally done with the writes kept out.
     *
     * Any write counts, whichever file it is to: writes are few and short, and a read is cheap
     * to repeat. Called from inside a write, [read] runs once and at once: that is the writer
     * looking at its own file, and nobody else can begin a write meanwhile.
     */
    fun <T> reading(read: () -> T): T {
        repeat(UNGUARDED_READS) {
            // Taken with the lock held, so no write but the caller's own is under way at this point.
            val before = synchronized(lock) { begun.get() }
            val result = runCatching(read)
            if (begun.get() == before) return result.getOrThrow()
        }
        return synchronized(lock) { read() }
    }

    private const val UNGUARDED_READS = 2
}
