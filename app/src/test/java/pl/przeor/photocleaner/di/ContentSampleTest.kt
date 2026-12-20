package pl.przeor.photocleaner.di

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest

class ContentSampleTest {
    private val small = ByteArray(5000) { (it * 31 + 7).toByte() }

    /** Large enough to be sampled in windows with gaps between them. */
    private val large = ByteArray(64 * 4096 + 100_000) { (it * 31 + it / 4096).toByte() }

    private fun sample(data: ByteArray, changed: List<LongRange> = emptyList()): List<Byte> =
        ContentSample.of(data.size.toLong(), changed) { position, size -> data.copyOfRange(position.toInt(), position.toInt() + size) }.toList()

    private fun ByteArray.with(vararg positions: Int): ByteArray = copyOf().also { copy ->
        for (position in positions) copy[position] = (copy[position].toInt() xor 0x5A).toByte()
    }

    @Test
    fun aSmallFileIsSampledWhole() {
        assertEquals(listOf(0L until 5000L), ContentSample.windows(5000))
        assertEquals(listOf(0L until 64L * 4096), ContentSample.windows(64L * 4096))
        assertEquals(MessageDigest.getInstance("SHA-256").digest(small).toList(), sample(small))
        for (position in listOf(0, 1, 2500, 4998, 4999)) assertNotEquals("byte $position", sample(small), sample(small.with(position)))
    }

    @Test
    fun anEmptyFileHasASampleAndIsNotRead() {
        assertTrue(ContentSample.windows(0).isEmpty())
        val sample = ContentSample.of(0, emptyList()) { _, _ -> throw AssertionError("there is nothing to read") }
        assertEquals(MessageDigest.getInstance("SHA-256").digest().toList(), sample.toList())
    }

    @Test
    fun aLargeFileIsSampledFromItsFirstByteToItsLast() {
        for (length in listOf(64L * 4096 + 1, 64L * 4096 + 62, 64L * 4096 + 63, large.size.toLong(), 5_000_000_000L)) {
            val windows = ContentSample.windows(length)
            assertEquals(64, windows.size)
            assertEquals(0L, windows.first().first)
            assertEquals("the end of a file of $length bytes", length - 1, windows.last().last)
            for (window in windows) assertEquals(4096L, window.last - window.first + 1)
            for ((earlier, later) in windows.zipWithNext()) assertTrue("no byte twice in $length bytes", later.first > earlier.last)
        }
        val windows = ContentSample.windows(large.size.toLong())
        assertNotEquals(sample(large), sample(large.with(0)))
        assertNotEquals(sample(large), sample(large.with(large.size - 1)))
        assertNotEquals(sample(large), sample(large.with(windows[31].first.toInt())))
        assertNotEquals(sample(large), sample(large.with(windows[40].last.toInt())))
        // Between two windows nothing is looked at: this is a sample.
        assertEquals(sample(large), sample(large.with(windows[0].last.toInt() + 1)))
    }

    @Test
    fun whatTheWriteChangesIsLeftOut() {
        val changed = listOf(100L..119L)
        val before = sample(small, changed)

        assertEquals(before, sample(small.with(100, 110, 119), changed))
        assertNotEquals("the byte before the range", before, sample(small.with(99), changed))
        assertNotEquals("the byte after the range", before, sample(small.with(120), changed))
        assertNotEquals("what is left out is not the same as nothing left out", before, sample(small))
    }

    @Test
    fun rangesAtTheVeryStartAndEndAreLeftOutToo() {
        val changed = listOf(0L..9L, 4990L..4999L)
        val before = sample(small, changed)

        assertEquals(before, sample(small.with(0, 9, 4990, 4999), changed))
        assertNotEquals(before, sample(small.with(10), changed))
        assertNotEquals(before, sample(small.with(4989), changed))
    }

    @Test
    fun rangesThatOverlapOrComeOutOfOrderAreLeftOutOnce() {
        val changed = listOf(140L..200L, 100L..150L, 120L..130L)
        val before = sample(small, changed)

        assertEquals(before, sample(small, listOf(100L..200L)))
        assertEquals(before, sample(small.with(100, 125, 131, 139, 151, 200), changed))
        assertNotEquals(before, sample(small.with(99), changed))
        assertNotEquals(before, sample(small.with(201), changed))
    }

    @Test
    fun aRangeAcrossTwoWindowsIsLeftOutOfBoth() {
        val windows = ContentSample.windows(large.size.toLong())
        val from = windows[0].last.toInt() - 50
        val to = windows[1].first.toInt() + 50
        val changed = listOf(from.toLong()..to.toLong())
        val before = sample(large, changed)

        assertEquals(before, sample(large.with(from, windows[0].last.toInt(), windows[1].first.toInt(), to), changed))
        assertNotEquals(before, sample(large.with(from - 1), changed))
        assertNotEquals(before, sample(large.with(to + 1), changed))
    }

    @Test
    fun aRangeBeyondTheSampleChangesNothing() {
        val windows = ContentSample.windows(large.size.toLong())
        val gap = windows[0].last + 10..windows[0].last + 20

        assertEquals(sample(large), sample(large, listOf(gap)))
        assertEquals(sample(small), sample(small, listOf(6000L..6100L)))
    }
}
