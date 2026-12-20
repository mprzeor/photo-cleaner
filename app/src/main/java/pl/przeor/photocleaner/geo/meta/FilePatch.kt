package pl.przeor.photocleaner.geo.meta

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.min

/**
 * A change to a file, described before a single byte is touched: the byte ranges to write and the
 * size the file has afterwards. Planning a write this way lets the bytes it is about to destroy be
 * saved first – [inverse] is the patch that puts the file back exactly as it was.
 */
class FilePatch(val writes: List<Write>, val size: Long) {

    class Write(val offset: Long, val bytes: ByteArray)

    /**
     * The patch that undoes this one on [target], read from the still unchanged file: the original
     * bytes of every range this patch overwrites or cuts off, and the original size. Applying it is
     * safe at any point – before, halfway through or after this patch – and any number of times.
     */
    fun inverse(target: RandomAccessTarget): FilePatch {
        val originalSize = target.size()
        val saved = ArrayList<Write>(writes.size + 1)
        for (write in writes) {
            val end = min(write.offset + write.bytes.size, originalSize)
            if (end > write.offset) saved += Write(write.offset, Mp4Atoms.readBytes(target, write.offset, (end - write.offset).toInt()))
        }
        if (size < originalSize) {
            val cut = originalSize - size
            if (cut > MAX_CUT) throw IOException("The write would cut $cut bytes off the file")
            saved += Write(size, Mp4Atoms.readBytes(target, size, cut.toInt()))
        }
        return FilePatch(saved, originalSize)
    }

    fun applyTo(target: RandomAccessTarget) {
        for (write in writes) target.writeFully(write.offset, ByteBuffer.wrap(write.bytes))
        target.truncate(size)
        target.flush()
    }

    /** True when [target] has the size and, in every range of this patch, the bytes it writes. */
    fun isAppliedTo(target: RandomAccessTarget): Boolean {
        if (target.size() != size) return false
        return writes.all { write ->
            write.offset + write.bytes.size <= size &&
                Mp4Atoms.readBytes(target, write.offset, write.bytes.size).contentEquals(write.bytes)
        }
    }

    /**
     * True when [target] is what a file holds while this patch is being applied to it, or taken
     * back with [inverse] (what [inverse] returned before the write), wherever that stopped – and
     * so also right before and right after. Its size lies between the two sizes, and every byte
     * that either patch writes is the one this patch puts there or the one that was there before.
     * A file of which that is not true is another file.
     */
    fun isUnderWay(target: RandomAccessTarget, inverse: FilePatch): Boolean {
        val length = target.size()
        if (length < min(size, inverse.size) || length > max(size, inverse.size)) return false
        return agreesWith(target, length, inverse) && inverse.agreesWith(target, length, this)
    }

    /** True when, wherever this patch writes within the first [length] bytes of [target], the byte there is the one this patch or [other] writes. */
    private fun agreesWith(target: RandomAccessTarget, length: Long, other: FilePatch): Boolean {
        for (write in writes) {
            val end = min(write.offset + write.bytes.size, length)
            if (end <= write.offset) continue
            val held = Mp4Atoms.readBytes(target, write.offset, (end - write.offset).toInt())
            for (i in held.indices) {
                if (held[i] != write.bytes[i] && held[i] != other.byteAt(write.offset + i)) return false
            }
        }
        return true
    }

    /** The byte this patch writes at [position]; null when it writes none there. */
    private fun byteAt(position: Long): Byte? {
        for (write in writes) {
            val index = position - write.offset
            if (index >= 0 && index < write.bytes.size) return write.bytes[index.toInt()]
        }
        return null
    }

    fun writeTo(out: OutputStream) {
        val data = DataOutputStream(out)
        data.writeInt(MAGIC)
        data.writeLong(size)
        data.writeInt(writes.size)
        for (write in writes) {
            data.writeLong(write.offset)
            data.writeInt(write.bytes.size)
            data.write(write.bytes)
        }
        data.flush()
    }

    companion object {
        private const val MAGIC = 0x47465031 // "GFP1"
        private const val MAX_CUT = 128L * 1024 * 1024

        /** Reads what [writeTo] wrote; throws when the data is incomplete or not a patch. */
        fun readFrom(input: InputStream): FilePatch {
            val data = DataInputStream(input)
            try {
                if (data.readInt() != MAGIC) throw IOException("Not a saved patch")
                val size = data.readLong()
                val count = data.readInt()
                if (size < 0 || count < 0) throw IOException("The saved patch is corrupted")
                val writes = ArrayList<Write>()
                repeat(count) {
                    val offset = data.readLong()
                    val length = data.readInt()
                    if (offset < 0 || length < 0) throw IOException("The saved patch is corrupted")
                    writes += Write(offset, ByteArray(length).also(data::readFully))
                }
                return FilePatch(writes, size)
            } catch (e: EOFException) {
                throw IOException("The saved patch is incomplete", e)
            }
        }
    }
}
