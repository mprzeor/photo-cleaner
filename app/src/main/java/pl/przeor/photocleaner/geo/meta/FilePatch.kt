package pl.przeor.photocleaner.geo.meta

import java.nio.ByteBuffer

/** A change to a file, worked out before a byte is touched: the byte ranges to write and the size the file has afterwards. */
class FilePatch(val writes: List<Write>, val size: Long) {

    class Write(val offset: Long, val bytes: ByteArray)

    fun applyTo(target: RandomAccessTarget) {
        for (write in writes) target.writeFully(write.offset, ByteBuffer.wrap(write.bytes))
        target.truncate(size)
    }
}
