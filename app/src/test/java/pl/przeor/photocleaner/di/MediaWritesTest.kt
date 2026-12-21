package pl.przeor.photocleaner.di

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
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

    // --- what a scan reads ----------------------------------------------------------------------

    /** A write by somebody else, from start to end; false when it could not get in within [waitMillis]. */
    private fun aWriteGetsIn(waitMillis: Long = 5_000): Boolean {
        val isIn = CountDownLatch(1)
        thread { MediaWrites.exclusive { isIn.countDown() } }
        return isIn.await(waitMillis, TimeUnit.MILLISECONDS)
    }

    @Test
    fun `a read that no write came across is done once`() {
        val reads = AtomicInteger()

        assertEquals("the date", MediaWrites.reading { reads.incrementAndGet(); "the date" })
        assertEquals(1, reads.get())
    }

    @Test
    fun `a read that a write came across is done again`() {
        val reads = AtomicInteger()

        val read = MediaWrites.reading {
            if (reads.incrementAndGet() == 1) {
                assertTrue(aWriteGetsIn())
                "half of the old file and half of the new one"
            } else {
                "the new file"
            }
        }

        assertEquals("the new file", read)
        assertEquals(2, reads.get())
    }

    @Test
    fun `a read that failed while a write went on is done again`() {
        // A file half written may not parse at all: that says nothing about the file.
        val reads = AtomicInteger()

        val read = MediaWrites.reading {
            if (reads.incrementAndGet() == 1) {
                assertTrue(aWriteGetsIn())
                throw IOException("not a JPEG")
            }
            "the new file"
        }

        assertEquals("the new file", read)
    }

    @Test
    fun `a read that fails with no write about fails`() {
        val reads = AtomicInteger()

        val outcome = runCatching { MediaWrites.reading { reads.incrementAndGet(); throw IOException("not a JPEG") } }

        assertEquals("not a JPEG", outcome.exceptionOrNull()?.message)
        assertEquals(1, reads.get())
    }

    @Test
    fun `a read waits for the write that is under way`() {
        val writerIsIn = CountDownLatch(1)
        val writerMayLeave = CountDownLatch(1)
        val readStarted = CountDownLatch(1)
        val writer = thread {
            MediaWrites.exclusive {
                writerIsIn.countDown()
                writerMayLeave.await()
            }
        }
        assertTrue(writerIsIn.await(5, TimeUnit.SECONDS))
        val reader = thread { MediaWrites.reading { readStarted.countDown() } }

        assertFalse("the file was read while it was being written", readStarted.await(300, TimeUnit.MILLISECONDS))
        writerMayLeave.countDown()
        assertTrue("the read never got its turn", readStarted.await(5, TimeUnit.SECONDS))
        writer.join(5_000)
        reader.join(5_000)
    }

    @Test
    fun `a read that keeps being overtaken is done with the writes kept out`() {
        val gotIn = ArrayList<Boolean>()

        val read = MediaWrites.reading {
            // A write sets out during every read. The first ones get in at once.
            gotIn += aWriteGetsIn(waitMillis = if (gotIn.size < 2) 5_000 else 300)
            "read ${gotIn.size}"
        }

        assertEquals(listOf(true, true, false), gotIn)
        assertEquals("read 3", read)
        // Nothing is left held: the write that had to wait is through by now, and so is the next.
        assertTrue(aWriteGetsIn())
    }

    @Test
    fun `reads do not wait for each other`() {
        // Scans read several files at a time.
        val read = MediaWrites.reading {
            val reads = AtomicInteger()
            val other = thread { MediaWrites.reading { reads.incrementAndGet() } }
            other.join(5_000)
            reads.get()
        }

        assertEquals("a second read had to wait for the first one", 1, read)
    }

    @Test
    fun `the writer reads its own file without waiting for itself`() {
        val reads = AtomicInteger()
        val done = CountDownLatch(1)
        var read: String? = null
        val writer = thread {
            MediaWrites.exclusive {
                read = MediaWrites.reading { reads.incrementAndGet(); "what was just written" }
                done.countDown()
            }
        }

        assertTrue("the writer is stuck waiting for itself", done.await(5, TimeUnit.SECONDS))
        writer.join(5_000)
        assertEquals("what was just written", read)
        assertEquals(1, reads.get())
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
