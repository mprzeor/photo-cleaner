package pl.przeor.photocleaner.di

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.przeor.photocleaner.timeline.io.ReplaceJournal
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class StartupRecoveryTest {
    private val scope = CoroutineScope(SupervisorJob())
    private val saved = ReplaceJournal.Recovered("clip.mp4", ReplaceJournal.Recovered.State.FINISHED)

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun `starts without being asked and repairs Geo's files before Timeline's`() {
        val order = Collections.synchronizedList(ArrayList<String>())
        val done = CountDownLatch(1)
        StartupRecovery(
            scope,
            geo = {
                Thread.sleep(50) // Timeline must wait for this, not merely start later
                order += "geo"
                emptyList()
            },
            timeline = {
                order += "timeline"
                done.countDown()
                emptyList()
            },
        )

        assertTrue("the repairs did not run on their own", done.await(5, TimeUnit.SECONDS))
        assertEquals(listOf("geo", "timeline"), order)
    }

    @Test
    fun `each function is told once what was repaired among its files`() = runBlocking {
        val recovery = StartupRecovery(scope, geo = { listOf("photo.jpg was put back") }, timeline = { listOf(saved) })

        withTimeout(5_000) {
            assertEquals(listOf("photo.jpg was put back"), recovery.geoNotes())
            assertEquals(listOf(saved), recovery.timelineRecovered())
            // A view model created again in the same run of the app has nothing new to report.
            assertEquals(emptyList<String>(), recovery.geoNotes())
            assertEquals(emptyList<ReplaceJournal.Recovered>(), recovery.timelineRecovered())
        }
    }

    @Test
    fun `no function gets going before both repairs are finished`() = runBlocking {
        val timelineMayFinish = CountDownLatch(1)
        val recovery = StartupRecovery(
            scope,
            geo = { listOf("note") },
            timeline = {
                timelineMayFinish.await()
                listOf(saved)
            },
        )

        val geo = async { recovery.geoNotes() }
        val timeline = async { recovery.timelineRecovered() }
        assertNull("Geo went ahead while Timeline's repair was still running", withTimeoutOrNull(300) { geo.await() })
        assertNull(withTimeoutOrNull(100) { timeline.await() })

        timelineMayFinish.countDown()
        withTimeout(5_000) {
            assertEquals(listOf("note"), geo.await())
            assertEquals(listOf(saved), timeline.await())
        }
    }

    @Test
    fun `a scan waits until both repairs are finished`() = runBlocking {
        val geoMayFinish = CountDownLatch(1)
        val timelineMayFinish = CountDownLatch(1)
        val recovery = StartupRecovery(
            scope,
            geo = {
                geoMayFinish.await()
                emptyList()
            },
            timeline = {
                timelineMayFinish.await()
                emptyList()
            },
        )

        val scan = async { recovery.await() }
        assertNull("the scan went ahead while Geo's repair was still running", withTimeoutOrNull(200) { scan.await() })
        geoMayFinish.countDown()
        assertNull("the scan went ahead while Timeline's repair was still running", withTimeoutOrNull(200) { scan.await() })
        timelineMayFinish.countDown()
        withTimeout(5_000) { scan.await() }
    }

    @Test
    fun `a scan is not held up for ever by a repair that failed`() = runBlocking {
        val recovery = StartupRecovery(scope, geo = { throw IllegalStateException("storage gone") }, timeline = { throw IllegalStateException("storage gone") })

        withTimeout(5_000) { recovery.await() }
    }

    @Test
    fun `a failed Geo repair does not keep Timeline's from running`() = runBlocking {
        val recovery = StartupRecovery(scope, geo = { throw IllegalStateException("storage gone") }, timeline = { listOf(saved) })

        withTimeout(5_000) { assertEquals(listOf(saved), recovery.timelineRecovered()) }
    }
}
