package pl.przeor.photocleaner.geo.meta

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer

class FilePatchTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val original = ByteArray(100) { it.toByte() }

    private fun file(): File = temp.newFile().also { it.writeBytes(original) }

    private fun bytes(size: Int, value: Int) = ByteArray(size) { value.toByte() }

    @Test
    fun `inverse puts back a file that grew`() {
        val file = file()
        val patch = FilePatch(listOf(FilePatch.Write(40, bytes(30, 0xAA)), FilePatch.Write(95, bytes(20, 0xBB))), 115)

        val inverse = Mp4TestSupport.withTarget(file) { target ->
            patch.inverse(target).also { patch.applyTo(target) }
        }
        assertEquals(115, file.length())
        assertFalse(file.readBytes().copyOf(100).contentEquals(original))

        Mp4TestSupport.withTarget(file) { inverse.applyTo(it) }
        assertArrayEquals(original, file.readBytes())
    }

    @Test
    fun `inverse puts back a file that shrank`() {
        val file = file()
        val patch = FilePatch(listOf(FilePatch.Write(10, bytes(5, 0xCC))), 60)

        val inverse = Mp4TestSupport.withTarget(file) { target ->
            patch.inverse(target).also { patch.applyTo(target) }
        }
        assertEquals(60, file.length())

        Mp4TestSupport.withTarget(file) { inverse.applyTo(it) }
        assertArrayEquals(original, file.readBytes())
    }

    @Test
    fun `inverse works on a half-applied patch and may be applied twice`() {
        val file = file()
        val patch = FilePatch(listOf(FilePatch.Write(0, bytes(50, 0x11)), FilePatch.Write(50, bytes(80, 0x22))), 130)

        Mp4TestSupport.withTarget(file) { target ->
            val inverse = patch.inverse(target)
            // The write dies after the first range and a part of the second one.
            target.writeFully(0, ByteBuffer.wrap(patch.writes[0].bytes))
            target.writeFully(50, ByteBuffer.wrap(patch.writes[1].bytes, 0, 7))
            inverse.applyTo(target)
            inverse.applyTo(target)
        }
        assertArrayEquals(original, file.readBytes())
    }

    @Test
    fun `isAppliedTo tells whether the file holds the patch`() {
        val file = file()
        val patch = FilePatch(listOf(FilePatch.Write(40, bytes(30, 0xAA))), 100)
        Mp4TestSupport.withTarget(file) { target ->
            assertFalse(patch.isAppliedTo(target))
            patch.applyTo(target)
            assertTrue(patch.isAppliedTo(target))
            target.writeFully(45, ByteBuffer.wrap(bytes(1, 0x00)))
            assertFalse(patch.isAppliedTo(target))
        }
    }

    // ---- telling a file that is being patched from another file ---------------------------------

    /** The file with [bytes] put in at [offset], as another writer would. */
    private fun File.holding(offset: Int, vararg bytes: Int): File = also { file ->
        java.io.RandomAccessFile(file, "rw").use { raf ->
            raf.seek(offset.toLong())
            raf.write(ByteArray(bytes.size) { bytes[it].toByte() })
        }
    }

    private fun underWay(file: File, patch: FilePatch, inverse: FilePatch): Boolean =
        Mp4TestSupport.withTarget(file) { patch.isUnderWay(it, inverse) }

    @Test
    fun `a file is recognised before, during and after a patch that makes it grow`() {
        val file = file()
        val patch = FilePatch(listOf(FilePatch.Write(40, bytes(30, 0xAA)), FilePatch.Write(95, bytes(20, 0xBB))), 115)
        val inverse = Mp4TestSupport.withTarget(file) { patch.inverse(it) }

        assertTrue("untouched", underWay(file, patch, inverse))
        // Killed inside the first range, then inside the second, which makes the file longer.
        file.holding(40, 0xAA, 0xAA, 0xAA)
        assertTrue("first range begun", underWay(file, patch, inverse))
        Mp4TestSupport.withTarget(file) { it.writeFully(40, ByteBuffer.wrap(bytes(30, 0xAA))) }
        Mp4TestSupport.withTarget(file) { it.writeFully(95, ByteBuffer.wrap(bytes(12, 0xBB))) }
        assertEquals(107, file.length())
        assertTrue("second range begun", underWay(file, patch, inverse))
        Mp4TestSupport.withTarget(file) { patch.applyTo(it) }
        assertTrue("applied", underWay(file, patch, inverse))
        // And on the way back.
        Mp4TestSupport.withTarget(file) { it.writeFully(40, ByteBuffer.wrap(original, 40, 10)) }
        assertTrue("being taken back", underWay(file, patch, inverse))
    }

    @Test
    fun `a file is recognised before, during and after a patch that makes it shrink`() {
        val file = file()
        val patch = FilePatch(listOf(FilePatch.Write(10, bytes(5, 0xCC))), 60)
        val inverse = Mp4TestSupport.withTarget(file) { patch.inverse(it) }

        assertTrue("untouched", underWay(file, patch, inverse))
        file.holding(10, 0xCC, 0xCC)
        assertTrue("begun, not yet cut", underWay(file, patch, inverse))
        Mp4TestSupport.withTarget(file) { patch.applyTo(it) }
        assertEquals(60, file.length())
        assertTrue("applied", underWay(file, patch, inverse))
        // Taken back as far as a part of what was cut off.
        Mp4TestSupport.withTarget(file) { it.writeFully(60, ByteBuffer.wrap(original, 60, 25)) }
        assertTrue("being taken back", underWay(file, patch, inverse))
    }

    @Test
    fun `a file that holds something else where the patch writes is another file`() {
        val patch = FilePatch(listOf(FilePatch.Write(40, bytes(30, 0xAA)), FilePatch.Write(95, bytes(20, 0xBB))), 115)
        val inverse = Mp4TestSupport.withTarget(file()) { patch.inverse(it) }

        // One byte that is neither the old nor the new one, in the first range and in the second.
        assertFalse(underWay(file().holding(55, 0x11), patch, inverse))
        assertFalse(underWay(file().holding(97, 0x11), patch, inverse))
        // The same goes for a file with the patch in it.
        val applied = file().also { file -> Mp4TestSupport.withTarget(file) { patch.applyTo(it) } }
        assertTrue(underWay(applied, patch, inverse))
        assertFalse(underWay(applied.holding(110, 0x11), patch, inverse))
        // What lies outside the ranges is not the patch's business.
        assertTrue(underWay(file().holding(5, 0x11), patch, inverse))
    }

    @Test
    fun `a file that holds something else where the patch cuts it off is another file`() {
        // The patch writes five bytes and cuts the file from 100 to 60: the 40 it cuts off are
        // written by the undo alone, and they have to be the ones that were there.
        val patch = FilePatch(listOf(FilePatch.Write(10, bytes(5, 0xCC))), 60)
        val inverse = Mp4TestSupport.withTarget(file()) { patch.inverse(it) }

        assertFalse(underWay(file().holding(60, 0x11), patch, inverse))
        assertFalse(underWay(file().holding(99, 0x11), patch, inverse))
        // Half-way back: 20 of the 40 are there again, one of them wrong.
        val halfWayBack = file().also { it.writeBytes(original.copyOf(80)) }.holding(10, 0xCC, 0xCC, 0xCC, 0xCC, 0xCC)
        assertTrue(underWay(halfWayBack, patch, inverse))
        assertFalse(underWay(halfWayBack.holding(70, 0x11), patch, inverse))
    }

    @Test
    fun `a file shorter or longer than the patch can leave it is another file`() {
        val patch = FilePatch(listOf(FilePatch.Write(40, bytes(30, 0xAA)), FilePatch.Write(95, bytes(20, 0xBB))), 115)
        val inverse = Mp4TestSupport.withTarget(file()) { patch.inverse(it) }

        assertFalse(underWay(file().also { it.writeBytes(original.copyOf(99)) }, patch, inverse))
        assertFalse(underWay(file().also { it.writeBytes(original + bytes(16, 0xBB)) }, patch, inverse))
        assertTrue(underWay(file().also { it.writeBytes(original + bytes(15, 0xBB)) }, patch, inverse))
    }

    @Test
    fun `a saved patch reads back`() {
        val patch = FilePatch(listOf(FilePatch.Write(7, bytes(3, 0x01)), FilePatch.Write(1L shl 33, bytes(0, 0))), 12345678901L)
        val saved = ByteArrayOutputStream().also(patch::writeTo).toByteArray()

        val read = FilePatch.readFrom(ByteArrayInputStream(saved))

        assertEquals(patch.size, read.size)
        assertEquals(patch.writes.map { it.offset }, read.writes.map { it.offset })
        assertArrayEquals(patch.writes[0].bytes, read.writes[0].bytes)
        assertEquals(0, read.writes[1].bytes.size)
    }

    @Test
    fun `an incomplete or foreign saved patch is refused`() {
        val patch = FilePatch(listOf(FilePatch.Write(7, bytes(30, 0x01))), 99)
        val saved = ByteArrayOutputStream().also(patch::writeTo).toByteArray()
        for (broken in listOf(saved.copyOf(saved.size - 1), saved.copyOf(5), ByteArray(40))) {
            try {
                FilePatch.readFrom(ByteArrayInputStream(broken))
                throw AssertionError("expected failure")
            } catch (e: IOException) {
                // expected
            }
        }
    }
}
