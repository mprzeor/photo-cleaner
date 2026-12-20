package pl.przeor.photocleaner.geo.meta

import java.io.IOException
import java.nio.ByteBuffer

/** ISO BMFF (MP4/MOV/3GP) atom parsing shared by the GPS and date writers. */
object Mp4Atoms {
    val LATIN1 = Charsets.ISO_8859_1

    data class Atom(val type: String, val offset: Long, val size: Long, val headerSize: Int) {
        val end: Long get() = offset + size
        val bodyOffset: Long get() = offset + headerSize
    }

    /** Top-level atoms of [target] in the byte range [start, end). */
    fun parseFile(target: RandomAccessTarget, start: Long, end: Long): List<Atom> {
        val result = ArrayList<Atom>()
        val header = ByteBuffer.allocate(8)
        var pos = start
        while (end - pos >= 8) {
            header.clear()
            target.readFully(pos, header)
            header.flip()
            var size = header.int.toLong() and 0xFFFFFFFFL
            val type = readType(header)
            var headerSize = 8
            when (size) {
                1L -> {
                    header.clear()
                    target.readFully(pos + 8, header)
                    header.flip()
                    size = header.long
                    headerSize = 16
                }
                0L -> size = end - pos
            }
            if (size < headerSize || pos + size > end) {
                throw IOException("Corrupted file structure (atom '$type' at offset $pos)")
            }
            result += Atom(type, pos, size, headerSize)
            pos += size
        }
        return result
    }

    /** Atoms inside `buf[start, end)`; offsets are relative to the buffer. */
    fun parseChildren(buf: ByteArray, start: Int, end: Int): List<Atom> {
        val bb = ByteBuffer.wrap(buf)
        val result = ArrayList<Atom>()
        var pos = start
        // Old QuickTime files may end 'udta' with 4 zero bytes; anything shorter than a header is ignored.
        while (end - pos >= 8) {
            var size = bb.getInt(pos).toLong() and 0xFFFFFFFFL
            val type = String(buf, pos + 4, 4, LATIN1)
            var headerSize = 8
            when (size) {
                1L -> {
                    if (end - pos < 16) throw IOException("Corrupted atom '$type'")
                    size = bb.getLong(pos + 8)
                    headerSize = 16
                }
                0L -> size = (end - pos).toLong()
            }
            if (size < headerSize || pos + size > end) throw IOException("Corrupted atom '$type' (size $size)")
            result += Atom(type, pos.toLong(), size, headerSize)
            pos += size.toInt()
        }
        return result
    }

    fun children(buf: ByteArray, parent: Atom): List<Atom> =
        parseChildren(buf, parent.bodyOffset.toInt(), parent.end.toInt())

    /** Parses [buf] as one complete `moov` atom and returns it. */
    fun moovAtom(buf: ByteArray): Atom {
        val atom = parseChildren(buf, 0, buf.size).firstOrNull() ?: throw IOException("Empty 'moov' atom")
        if (atom.type != "moov" || atom.size != buf.size.toLong()) throw IOException("Invalid 'moov' atom")
        return atom
    }

    fun readBytes(target: RandomAccessTarget, position: Long, length: Int): ByteArray {
        val buf = ByteBuffer.allocate(length)
        target.readFully(position, buf)
        return buf.array()
    }

    fun atomHeader(size: Long, type: String): ByteArray =
        if (size <= 0xFFFFFFFFL) {
            ByteBuffer.allocate(8).putInt(size.toInt()).put(type.toByteArray(LATIN1)).array()
        } else {
            ByteBuffer.allocate(16).putInt(1).put(type.toByteArray(LATIN1)).putLong(size).array()
        }

    fun wrap(type: String, body: ByteArray): ByteArray {
        val size = 8L + body.size
        if (size > 0xFFFFFFFFL) throw IOException("Atom '$type' is too large")
        return atomHeader(size, type) + body
    }

    private fun readType(buf: ByteBuffer): String {
        val bytes = ByteArray(4)
        buf.get(bytes)
        return String(bytes, LATIN1)
    }
}
