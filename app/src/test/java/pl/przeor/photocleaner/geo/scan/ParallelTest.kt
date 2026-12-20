package pl.przeor.photocleaner.geo.scan

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class ParallelTest {

    @Test
    fun `results keep the order of the items and every item is reported once`() = runBlocking {
        val reported = Collections.synchronizedList(ArrayList<Int>())

        val results = inParallel((1..50).toList(), parallelism = 4, onProgress = { reported += it }) { it * 2 }

        assertEquals((1..50).map { it * 2 }, results)
        assertEquals((1..50).toList(), reported.sorted())
    }

    @Test
    fun `as many items as allowed run at once and never more`() {
        val limit = 3
        val running = AtomicInteger()
        val peak = AtomicInteger()
        // The first items wait here until as many as allowed are in: proof that they really overlap.
        val allIn = CountDownLatch(limit)

        // On a pool of many threads: without the limit all forty items would be started at once.
        // (On the single thread of a plain runBlocking they could only ever run one after another.)
        runBlocking(Dispatchers.IO) {
            inParallel((1..40).toList(), parallelism = limit, onProgress = {}) {
                peak.accumulateAndGet(running.incrementAndGet(), ::maxOf)
                allIn.countDown()
                allIn.await(5, TimeUnit.SECONDS)
                Thread.sleep(5) // blocking work, like reading a file
                running.decrementAndGet()
            }
        }

        assertEquals(limit, peak.get())
    }

    @Test
    fun `items still running when the work is cancelled finish without reporting progress`() {
        val started = CountDownLatch(4)
        val release = CountDownLatch(1)
        val finished = AtomicInteger()
        val reported = AtomicInteger()

        val job = CoroutineScope(Dispatchers.IO).launch {
            inParallel((1..12).toList(), parallelism = 4, onProgress = { reported.incrementAndGet() }) {
                // Blocking work that cannot be interrupted, like reading a file.
                started.countDown()
                release.await()
                finished.incrementAndGet()
            }
        }
        assertTrue(started.await(10, TimeUnit.SECONDS))
        job.cancel()
        release.countDown()
        runBlocking { job.join() }

        assertEquals("the four items in flight ran to their end", 4, finished.get())
        assertEquals("but none of them reported progress after the cancellation", 0, reported.get())
    }
}
