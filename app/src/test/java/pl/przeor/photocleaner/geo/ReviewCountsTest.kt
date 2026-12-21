package pl.przeor.photocleaner.geo

import org.junit.Assert.assertEquals
import org.junit.Test

class ReviewCountsTest {
    private val counts = ReviewCounts<String>()

    @Test
    fun `a file passed over again after an undo is still one file`() {
        // A photo is fixed and the HEIC after it passed over; the undo goes back to the photo, and
        // fixing it again walks over the same HEIC.
        counts.passedOver("b.heic")
        counts.passedOver("b.heic")
        counts.passedOver("d.heic")

        assertEquals(2, counts.unsupported)
        assertEquals(0, counts.unmatched)
    }

    @Test
    fun `a file shown again without proposals is still one file`() {
        counts.shown("a.jpg", withProposals = false)
        counts.shown("a.jpg", withProposals = false)
        counts.shown("c.jpg", withProposals = false)
        counts.shown("e.jpg", withProposals = true)

        assertEquals(2, counts.unmatched)
        assertEquals(0, counts.unsupported)
    }

    @Test
    fun `what counts is how a file was shown the last time`() {
        // The undo took the position out of the only file that could have given one.
        counts.shown("a.jpg", withProposals = true)
        counts.shown("a.jpg", withProposals = false)
        assertEquals(1, counts.unmatched)

        counts.shown("a.jpg", withProposals = true)
        assertEquals(0, counts.unmatched)
    }

    @Test
    fun `a new scan starts from nothing`() {
        counts.passedOver("b.heic")
        counts.shown("a.jpg", withProposals = false)

        counts.clear()

        assertEquals(0, counts.unsupported)
        assertEquals(0, counts.unmatched)
    }
}
