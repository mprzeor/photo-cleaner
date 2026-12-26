package pl.przeor.photocleaner.geo.meta

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/** Positional read/write access to a file. */
class RandomAccessTarget(private val channel: FileChannel) {
    fun size(): Long = channel.size()

    fun readFully(position: Long, dst: ByteBuffer) {
        var pos = position
        while (dst.hasRemaining()) {
            val n = channel.read(dst, pos)
            if (n < 0) throw IOException("Unexpected end of file at offset $pos")
            pos += n
        }
    }

    fun writeFully(position: Long, src: ByteBuffer) {
        var pos = position
        while (src.hasRemaining()) pos += channel.write(src, pos)
    }

    fun truncate(size: Long) {
        channel.truncate(size)
    }
}

/** Opens [file] for [block]: to be read, or with [write] to be changed as well. */
fun <T> withTarget(file: File, write: Boolean = false, block: (RandomAccessTarget) -> T): T =
    RandomAccessFile(file, if (write) "rw" else "r").use { block(RandomAccessTarget(it.channel)) }
