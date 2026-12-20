package pl.przeor.photocleaner.geo.scan

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Runs [block] for every item, at most [parallelism] at a time, and returns the results in the
 * order of [items]. [onProgress] gets the number of items finished so far; it is called from the
 * worker threads, not necessarily in ascending order.
 *
 * [block] usually does blocking I/O and cannot be interrupted, so after a cancellation the items
 * already being worked on still run to their end – but they no longer report progress: whoever
 * cancelled has moved on and must not be told that the work is still going.
 */
suspend fun <T, R> inParallel(
    items: List<T>,
    parallelism: Int,
    onProgress: (done: Int) -> Unit,
    block: suspend (T) -> R,
): List<R> = coroutineScope {
    val done = AtomicInteger(0)
    val permits = Semaphore(parallelism)
    items.map { item ->
        async {
            permits.withPermit {
                ensureActive()
                val result = block(item)
                ensureActive()
                onProgress(done.incrementAndGet())
                result
            }
        }
    }.awaitAll()
}
