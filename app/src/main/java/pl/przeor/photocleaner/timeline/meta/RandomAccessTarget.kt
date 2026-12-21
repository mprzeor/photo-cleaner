package pl.przeor.photocleaner.timeline.meta

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/** Positional read/write access to a file; lets the MP4 writer work on a ParcelFileDescriptor, a temp file or an in-memory buffer in tests. */
interface RandomAccessTarget : AutoCloseable {
    fun size(): Long
    fun readFully(position: Long, dst: ByteBuffer)
    fun writeFully(position: Long, src: ByteBuffer)
    fun flush()
}

class ChannelTarget(
    private val readChannel: FileChannel,
    private val writeChannel: FileChannel?,
    private val closeables: List<AutoCloseable> = emptyList(),
) : RandomAccessTarget {
    override fun size(): Long = readChannel.size()

    override fun readFully(position: Long, dst: ByteBuffer) {
        var pos = position
        while (dst.hasRemaining()) {
            val n = readChannel.read(dst, pos)
            if (n < 0) throw IOException("Unexpected end of file at offset $pos")
            pos += n
        }
    }

    override fun writeFully(position: Long, src: ByteBuffer) {
        val channel = writeChannel ?: throw IOException("The file is open read-only")
        var pos = position
        while (src.hasRemaining()) pos += channel.write(src, pos)
    }

    override fun flush() {
        writeChannel?.force(true)
    }

    override fun close() {
        for (closeable in closeables) {
            try {
                closeable.close()
            } catch (_: Exception) {
                // Nothing left to do with a descriptor that fails to close.
            }
        }
    }
}

/**
 * A view of [inner] that remembers whether the storage failed to hand over bytes the file has
 * ([failure]). A parser that gives up on a file throws the same kind of exception for "this
 * header makes no sense" as it gets for "the storage went away half-way", and only the second is
 * a file that was not read. Reading past the end of the file is the parser following a damaged
 * header, and is not counted.
 */
class ReadWatch(private val inner: RandomAccessTarget) : RandomAccessTarget by inner {
    var failure: IOException? = null
        private set

    override fun size(): Long = try {
        inner.size()
    } catch (e: IOException) {
        failure = e
        throw e
    }

    override fun readFully(position: Long, dst: ByteBuffer) {
        val wanted = dst.remaining()
        val within = position >= 0 && position + wanted <= size()
        try {
            inner.readFully(position, dst)
        } catch (e: IOException) {
            if (within) failure = e
            throw e
        }
    }
}

/** Read/write access to a local file (used for the temp-copy fallback). */
fun fileTarget(file: File): RandomAccessTarget {
    val raf = RandomAccessFile(file, "rw")
    return ChannelTarget(raf.channel, raf.channel, listOf(raf))
}
