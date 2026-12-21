package pl.przeor.photocleaner.di

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class MediaWritesTest {

    @Test
    fun `a second writer waits until the first one is done`() {
        val firstIsIn = CountDownLatch(1)
        val firstMayLeave = CountDownLatch(1)
        val secondIsIn = CountDownLatch(1)
        val first = thread {
            MediaWrites.exclusive {
                firstIsIn.countDown()
                firstMayLeave.await()
            }
        }
        assertTrue(firstIsIn.await(5, TimeUnit.SECONDS))
        val second = thread { MediaWrites.exclusive { secondIsIn.countDown() } }

        assertFalse("two writers were in at the same time", secondIsIn.await(300, TimeUnit.MILLISECONDS))
        firstMayLeave.countDown()
        assertTrue("the second writer never got its turn", secondIsIn.await(5, TimeUnit.SECONDS))
        first.join(5_000)
        second.join(5_000)
    }

    @Test
    fun `writers of different parts of the app never overlap`() {
        val inside = AtomicInteger()
        val peak = AtomicInteger()
        val start = CountDownLatch(1)
        val threads = List(8) {
            thread {
                start.await()
                repeat(200) {
                    MediaWrites.exclusive {
                        peak.accumulateAndGet(inside.incrementAndGet(), ::maxOf)
                        Thread.yield()
                        inside.decrementAndGet()
                    }
                }
            }
        }
        start.countDown()
        threads.forEach { it.join(10_000) }

        assertEquals(1, peak.get())
    }

    @Test
    fun `a write that finishes an earlier save on its way does not block itself`() {
        val done = CountDownLatch(1)
        val writer = thread {
            MediaWrites.exclusive { MediaWrites.exclusive { done.countDown() } }
        }

        assertTrue("the writer is stuck waiting for itself", done.await(5, TimeUnit.SECONDS))
        writer.join(5_000)
    }

    @Test
    fun `the result of the write is handed back and a failure leaves the lock free`() {
        assertEquals(7, MediaWrites.exclusive { 7 })
        assertTrue(runCatching { MediaWrites.exclusive { error("disk full") } }.isFailure)

        val next = CountDownLatch(1)
        thread { MediaWrites.exclusive { next.countDown() } }
        assertTrue("a failed write kept the lock", next.await(5, TimeUnit.SECONDS))
    }
}
