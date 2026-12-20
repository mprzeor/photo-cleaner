package pl.przeor.photocleaner.di

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import pl.przeor.photocleaner.timeline.io.ReplaceJournal
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Finishes, once per app start, what an earlier run left half-done: Geo puts back the files whose
 * write was cut short, then Timeline completes the saves that were interrupted. As separate apps
 * each did this for itself when it started. In one app the repairs run before any function is
 * opened, so that none of them reads or changes a file another one has yet to repair.
 *
 * [geo] and [timeline] do the repairs and must not throw. They start right away, one after the
 * other. Each function waits for both and is told once what was repaired among its files; whatever
 * else reads or changes media files (a scan, a diagnosis) waits with [await].
 */
class StartupRecovery(
    scope: CoroutineScope,
    geo: () -> List<String>,
    timeline: () -> List<ReplaceJournal.Recovered>,
) {
    private val geoRun: Deferred<List<String>> = scope.async(Dispatchers.IO) { geo() }
    private val timelineRun: Deferred<List<ReplaceJournal.Recovered>> = scope.async(Dispatchers.IO) {
        geoRun.join()
        timeline()
    }
    private val geoTold = AtomicBoolean(false)
    private val timelineTold = AtomicBoolean(false)

    /** Waits until both repairs are finished. */
    suspend fun await() {
        timelineRun.join() // it starts only after Geo's
    }

    /** Waits for the repairs; returns Geo's notes for the user the first time, nothing after that. */
    suspend fun geoNotes(): List<String> {
        timelineRun.join()
        val notes = geoRun.await()
        return if (geoTold.compareAndSet(false, true)) notes else emptyList()
    }

    /** Waits for the repairs; returns what Timeline completed the first time, nothing after that. */
    suspend fun timelineRecovered(): List<ReplaceJournal.Recovered> {
        val recovered = timelineRun.await()
        return if (timelineTold.compareAndSet(false, true)) recovered else emptyList()
    }
}
