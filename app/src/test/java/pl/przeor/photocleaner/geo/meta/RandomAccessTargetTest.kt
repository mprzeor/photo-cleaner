package pl.przeor.photocleaner.geo.meta

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RandomAccessTargetTest {

    @get:Rule
    val temp = TemporaryFolder()

    /** Larger than the copy buffer, and of different lengths, as a photo and its rewritten version are. */
    private val old = ByteArray(600_000) { (it * 7 % 253).toByte() }
    private val new = ByteArray(600_200) { (it * 13 % 251).toByte() }

    private fun file(bytes: ByteArray): File = temp.newFile().also { it.writeBytes(bytes) }

    private fun isMix(content: ByteArray): Boolean {
        val first = file(old)
        val second = file(new)
        return Mp4TestSupport.withTarget(file(content)) { it.isMixOf(first, second) } &&
            // Whichever of the two is named first.
            Mp4TestSupport.withTarget(file(content)) { it.isMixOf(second, first) }
    }

    @Test
    fun `the one file and the other, whole, are recognised`() {
        assertTrue(isMix(old))
        assertTrue(isMix(new))
    }

    @Test
    fun `a file that is being overwritten with the other from the start is recognised wherever that stopped`() {
        // The new content over the old: the old length until the last step cuts or extends it.
        for (written in listOf(1, 262_144, 300_000, 599_999)) {
            assertTrue("$written bytes in", isMix(new.copyOf(written) + old.copyOfRange(written, old.size)))
        }
        assertTrue("past the end of the old one", isMix(new.copyOf(600_100)))
        // The old content going back over that.
        assertTrue(isMix(old.copyOf(100_000) + new.copyOfRange(100_000, 400_000) + old.copyOfRange(400_000, old.size)))
        assertTrue(isMix(old.copyOf(600_000) + new.copyOfRange(600_000, 600_200)))
    }

    @Test
    fun `a single byte that is in neither makes it another file`() {
        for (at in listOf(0, 262_143, 262_144, 599_999)) {
            val changed = old.copyOf().also { it[at] = 0xFE.toByte() }
            assertFalse("byte $at", isMix(changed))
        }
        // Past the end of the shorter one only the longer one counts.
        assertFalse(isMix(new.copyOf().also { it[600_100] = 0xFE.toByte() }))
        assertFalse(isMix(old + new.copyOfRange(600_000, 600_100) + ByteArray(100) { 0xFE.toByte() }))
    }

    @Test
    fun `past the end of the shorter one nothing but the longer one counts`() {
        val short = file(byteArrayOf(1, 2, 3))
        val long = file(byteArrayOf(1, 2, 3, 4, 5, 6))
        fun isMix(content: ByteArray) = Mp4TestSupport.withTarget(file(content)) { it.isMixOf(short, long) } &&
            Mp4TestSupport.withTarget(file(content)) { it.isMixOf(long, short) }

        assertTrue(isMix(byteArrayOf(1, 2, 3, 4, 5)))
        // Whatever stands there: a zero, a byte the shorter one has earlier on, anything.
        for (value in 0..255) {
            if (value != 4) assertFalse("byte $value", isMix(byteArrayOf(1, 2, 3, value.toByte(), 5)))
        }
    }

    @Test
    fun `a file shorter or longer than both is another file`() {
        assertFalse(isMix(old.copyOf(599_999)))
        assertFalse(isMix(new + 0))
        assertFalse(isMix(ByteArray(0)))
    }

    @Test
    fun `an unrelated file of a fitting length is another file`() {
        assertFalse(isMix(ByteArray(600_100) { (it * 3 % 247).toByte() }))
    }
}
