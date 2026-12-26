package pl.przeor.photocleaner.files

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
 * worker threads, one after another, so the number only grows.
 *
 * [block] usually does blocking I/O and cannot be interrupted, so after a cancellation the items
 * already being worked on still run to their end, and the caller waits for them.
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
                synchronized(done) { onProgress(done.incrementAndGet()) }
                result
            }
        }
    }.awaitAll()
}
