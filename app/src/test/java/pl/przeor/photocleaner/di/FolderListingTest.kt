package pl.przeor.photocleaner.di

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import pl.przeor.photocleaner.di.FolderListing.Answer
import java.io.IOException
import java.util.concurrent.CancellationException

class FolderListingTest {
    /** A provider that gives [answers] one after another, and the last of them from then on. */
    private class Provider(private vararg val answers: Answer<String>) {
        var asked = 0
        val waits = ArrayList<Long>()
        var checks = 0

        /** Run while a question is being answered and while a wait lasts: where a scan gets cancelled. */
        var whileAsking: () -> Unit = {}
        var whileWaiting: () -> Unit = {}

        fun whole(checkActive: () -> Unit = {}): List<String> = FolderListing.whole(
            ask = {
                whileAsking()
                answers[minOf(asked++, answers.size - 1)]
            },
            checkActive = {
                checks++
                checkActive()
            },
            sleep = {
                waits += it
                whileWaiting()
            },
        )
    }

    private fun loading(vararg rows: String) = Answer(rows.toList(), loading = true)

    private fun complete(vararg rows: String) = Answer(rows.toList())

    /** A scan that can be cancelled from outside, as a coroutine job is. */
    private class Scan {
        var cancelled = false

        fun checkActive() {
            if (cancelled) throw CancellationException("the scan was cancelled")
        }
    }

    @Test
    fun aCompleteAnswerIsTakenAtOnce() {
        val provider = Provider(complete("a.jpg", "b.jpg"))

        assertEquals(listOf("a.jpg", "b.jpg"), provider.whole())
        assertEquals(1, provider.asked)
        assertTrue(provider.waits.isEmpty())
        assertEquals("cancellation is looked at before the question, and not again", 1, provider.checks)

        assertEquals(emptyList<String>(), Provider(complete()).whole()) // an empty folder is a whole folder
    }

    @Test
    fun aFolderThatIsStillLoadingIsAskedForAgainUntilItIsWhole() {
        // A cloud drive answers with what it has so far, then with more, then with everything.
        val provider = Provider(loading(), loading("a.jpg"), complete("a.jpg", "b.jpg", "c.jpg"))

        assertEquals("the rows of the answers before the last are not listed twice", listOf("a.jpg", "b.jpg", "c.jpg"), provider.whole())
        assertEquals(3, provider.asked)
        assertEquals(listOf(FolderListing.RETRY_MS, FolderListing.RETRY_MS), provider.waits)
        assertEquals("cancellation is looked at before each question and before each wait", 3 + 2, provider.checks)
    }

    @Test
    fun whatIsThereSoFarIsNeverTakenForTheWholeFolder() {
        val provider = Provider(loading("a.jpg", "b.jpg"))
        try {
            provider.whole()
            fail("a folder that never finished loading was listed")
        } catch (e: IOException) {
            assertEquals("The folder is still loading its contents", e.message)
        }
        assertEquals(FolderListing.MAX_WAIT_MS, provider.waits.sum())
        assertEquals(provider.waits.size + 1, provider.asked) // asked once more after the last wait
    }

    @Test
    fun anAnswerThatComesAfterTheLastWaitStillCounts() {
        val waits = (FolderListing.MAX_WAIT_MS / FolderListing.RETRY_MS).toInt()
        val provider = Provider(*Array(waits) { loading() }, complete("a.jpg"))

        assertEquals(listOf("a.jpg"), provider.whole())
        assertEquals(waits, provider.waits.size)
    }

    @Test
    fun anErrorFromTheProviderIsAFailureWhateverRowsCameWithIt() {
        for (answer in listOf(Answer(listOf("a.jpg"), error = "No connection"), Answer(emptyList(), loading = true, error = "No connection"))) {
            val provider = Provider(answer)
            try {
                provider.whole()
                fail("a listing that came with an error was taken")
            } catch (e: IOException) {
                assertEquals("The folder could not be listed: No connection", e.message)
            }
            assertEquals(1, provider.asked)
            assertTrue(provider.waits.isEmpty())
        }

        // Also when it turns up only after some waiting.
        val later = Provider(loading("a.jpg"), Answer(listOf("a.jpg"), error = "Timed out"))
        try {
            later.whole()
            fail("a listing that ended in an error was taken")
        } catch (e: IOException) {
            assertEquals("The folder could not be listed: Timed out", e.message)
        }
        assertEquals(2, later.asked)
    }

    @Test
    fun aScanThatIsAlreadyCancelledAsksNothing() {
        val provider = Provider(complete("a.jpg"))
        val scan = Scan().apply { cancelled = true }

        assertCancelled { provider.whole(scan::checkActive) }
        assertEquals("the provider was asked although the scan was cancelled", 0, provider.asked)
    }

    @Test
    fun aScanCancelledWhileTheFolderIsAskedForDoesNotWait() {
        val provider = Provider(loading("a.jpg"))
        val scan = Scan()
        provider.whileAsking = { scan.cancelled = true }

        assertCancelled { provider.whole(scan::checkActive) }
        assertEquals(1, provider.asked)
        assertTrue("nothing is waited for once the scan is cancelled", provider.waits.isEmpty())
    }

    @Test
    fun aScanCancelledDuringAWaitDoesNotAskAgain() {
        // The next question could keep a slow provider busy for as long as it likes, and the
        // screen on "Listing files…" with it.
        val provider = Provider(loading("a.jpg"))
        val scan = Scan()
        provider.whileWaiting = { scan.cancelled = true }

        assertCancelled { provider.whole(scan::checkActive) }
        assertEquals(listOf(FolderListing.RETRY_MS), provider.waits)
        assertEquals("the provider was asked again after the scan was cancelled", 1, provider.asked)
    }

    @Test
    fun aCompleteAnswerIsTakenEvenWhenTheScanWasCancelledMeanwhile() {
        // The caller looks before it goes on to the next folder; the rows that are here are whole.
        val provider = Provider(complete("a.jpg"))
        val scan = Scan()
        provider.whileAsking = { scan.cancelled = true }

        assertEquals(listOf("a.jpg"), provider.whole(scan::checkActive))
    }

    private fun assertCancelled(listing: () -> Unit) {
        try {
            listing()
            fail("the listing went on after the scan was cancelled")
        } catch (e: CancellationException) {
            assertEquals("the scan was cancelled", e.message)
        }
    }
}
