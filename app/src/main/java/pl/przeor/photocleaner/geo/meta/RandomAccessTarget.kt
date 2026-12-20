package pl.przeor.photocleaner.geo.meta

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.security.MessageDigest
import kotlin.math.max
import kotlin.math.min

/** Positional read/write access to a file; lets the writers work on a ParcelFileDescriptor in the app and on a RandomAccessFile in tests. */
interface RandomAccessTarget : AutoCloseable {
    fun size(): Long
    fun readFully(position: Long, dst: ByteBuffer)
    fun writeFully(position: Long, src: ByteBuffer)
    fun truncate(size: Long)
    fun flush()
}

class ChannelTarget(
    private val readChannel: FileChannel,
    private val writeChannel: FileChannel,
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
        var pos = position
        while (src.hasRemaining()) pos += writeChannel.write(src, pos)
    }

    override fun truncate(size: Long) {
        writeChannel.truncate(size)
    }

    override fun flush() {
        writeChannel.force(true)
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

private const val COPY_BUFFER = 256 * 1024

/** Writes the whole content of the file to [out]. */
fun RandomAccessTarget.copyTo(out: OutputStream) {
    val size = size()
    val buffer = ByteBuffer.allocate(COPY_BUFFER)
    var position = 0L
    while (position < size) {
        buffer.clear()
        buffer.limit(min(COPY_BUFFER.toLong(), size - position).toInt())
        readFully(position, buffer)
        out.write(buffer.array(), 0, buffer.position())
        position += buffer.position()
    }
}

/** SHA-256 of the [length] bytes from [offset]. */
fun RandomAccessTarget.sha256(offset: Long, length: Long): ByteArray {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteBuffer.allocate(COPY_BUFFER)
    val end = offset + length
    var position = offset
    while (position < end) {
        buffer.clear()
        buffer.limit(min(COPY_BUFFER.toLong(), end - position).toInt())
        readFully(position, buffer)
        digest.update(buffer.array(), 0, buffer.position())
        position += buffer.position()
    }
    return digest.digest()
}

/** Makes the content identical to that of [file]: overwrites from the start, then cuts off what is left over. */
fun RandomAccessTarget.replaceWith(file: File) {
    val bytes = ByteArray(COPY_BUFFER)
    var position = 0L
    file.inputStream().use { input ->
        while (true) {
            val read = input.read(bytes)
            if (read < 0) break
            writeFully(position, ByteBuffer.wrap(bytes, 0, read))
            position += read
        }
    }
    truncate(position)
    flush()
}

/**
 * True when every byte of the content is the one [first] or [second] has at that place, and the
 * length lies between theirs: what a file holds while one of the two is being written over the
 * other from the start (see [replaceWith]), wherever that stopped – and so also when it holds
 * the one or the other whole. A file that is neither, nor on its way from one to the other, is
 * another file.
 */
fun RandomAccessTarget.isMixOf(first: File, second: File): Boolean {
    val size = size()
    if (size < min(first.length(), second.length()) || size > max(first.length(), second.length())) return false
    val actual = ByteBuffer.allocate(COPY_BUFFER)
    val one = ByteArray(COPY_BUFFER)
    val other = ByteArray(COPY_BUFFER)
    var position = 0L
    first.inputStream().use { inFirst ->
        second.inputStream().use { inSecond ->
            while (position < size) {
                val wanted = min(COPY_BUFFER.toLong(), size - position).toInt()
                actual.clear()
                actual.limit(wanted)
                readFully(position, actual)
                val ofFirst = inFirst.readUpTo(one, wanted)
                val ofSecond = inSecond.readUpTo(other, wanted)
                for (i in 0 until wanted) {
                    val now = actual.get(i)
                    if (!(i < ofFirst && now == one[i]) && !(i < ofSecond && now == other[i])) return false
                }
                position += wanted
            }
        }
    }
    return true
}

/** Reads up to [limit] bytes into [buffer], fewer only at the end of the stream; returns how many. */
private fun InputStream.readUpTo(buffer: ByteArray, limit: Int): Int {
    var total = 0
    while (total < limit) {
        val n = read(buffer, total, limit - total)
        if (n < 0) break
        total += n
    }
    return total
}

/** True when the content is, byte for byte, that of [file]. */
fun RandomAccessTarget.contentEquals(file: File): Boolean {
    val size = size()
    if (size != file.length()) return false
    val expected = ByteArray(COPY_BUFFER)
    val actual = ByteBuffer.allocate(COPY_BUFFER)
    var position = 0L
    file.inputStream().use { input ->
        while (position < size) {
            val wanted = min(COPY_BUFFER.toLong(), size - position).toInt()
            var read = 0
            while (read < wanted) {
                val n = input.read(expected, read, wanted - read)
                if (n < 0) return false
                read += n
            }
            actual.clear()
            actual.limit(wanted)
            readFully(position, actual)
            for (i in 0 until wanted) if (expected[i] != actual.get(i)) return false
            position += wanted
        }
    }
    return true
}
