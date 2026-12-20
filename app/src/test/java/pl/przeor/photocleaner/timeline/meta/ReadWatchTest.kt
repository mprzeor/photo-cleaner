package pl.przeor.photocleaner.timeline.meta

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.nio.ByteBuffer

class ReadWatchTest {

    @Test
    fun aVideoThatGaveNoDateWasReadWhenEitherReaderGotSomewhereWithIt() {
        assertTrue("its header was understood", MetadataReader.wasRead(parsed = true, retrieverOpened = false))
        assertTrue("the system's reader opened it", MetadataReader.wasRead(parsed = false, retrieverOpened = true))
        assertTrue(MetadataReader.wasRead(parsed = true, retrieverOpened = true))
        // Nothing is known about it then, which is not knowing that it has no date.
        assertFalse(MetadataReader.wasRead(parsed = false, retrieverOpened = false))
    }
    /** A file whose storage can be taken away. */
    private class Storage(private val data: ByteArray) : RandomAccessTarget {
        var away: IOException? = null
        var sizeUnknown: IOException? = null

        override fun size(): Long = sizeUnknown?.let { throw it } ?: data.size.toLong()

        override fun readFully(position: Long, dst: ByteBuffer) {
            away?.let { throw it }
            if (position < 0 || position + dst.remaining() > data.size) throw IOException("Unexpected end of file at offset $position")
            dst.put(data, position.toInt(), dst.remaining())
        }

        override fun writeFully(position: Long, src: ByteBuffer) = throw IOException("The file is open read-only")

        override fun flush() {}

        override fun close() {}
    }

    private val data = ByteArray(100) { it.toByte() }
    private val storage = Storage(data)
    private val watch = ReadWatch(storage)

    private fun read(position: Long, size: Int): ByteArray = Mp4Atoms.readBytes(watch, position, size)

    @Test
    fun readsThatWorkLeaveNothingBehind() {
        assertArrayEquals(data.copyOfRange(90, 100), read(90, 10))
        assertArrayEquals(data, read(0, 100))
        assertNull(watch.failure)
    }

    @Test
    fun bytesTheFileHasButTheStorageDoesNotGiveAreAFailedRead() {
        val gone = IOException("EIO")
        storage.away = gone

        try {
            read(90, 10) // up to the very last byte of the file
            fail("the storage is away")
        } catch (e: IOException) {
            assertSame(gone, e)
        }
        assertSame(gone, watch.failure)
    }

    @Test
    fun readingPastTheEndIsWhatADamagedHeaderLeadsTo() {
        for ((position, size) in listOf(91L to 10, 100L to 1, 5000L to 8, -1L to 4)) {
            try {
                read(position, size)
                fail("there are no such bytes")
            } catch (_: IOException) {
            }
            assertNull("$size bytes from $position", watch.failure)
        }
    }

    @Test
    fun aFileThatDoesNotSayHowLargeItIsWasNotRead() {
        val unknown = IOException("the descriptor is gone")
        storage.sizeUnknown = unknown

        try {
            watch.size()
            fail("the size cannot be asked")
        } catch (e: IOException) {
            assertSame(unknown, e)
        }
        assertSame(unknown, watch.failure)
    }
}
