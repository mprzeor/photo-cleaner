package pl.przeor.photocleaner.geo.meta

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer

/** Builders for tiny synthetic MP4 files used by the writer tests. */
object Mp4TestSupport {
    private val latin1 = Charsets.ISO_8859_1

    fun atom(type: String, vararg parts: ByteArray): ByteArray {
        val body = parts.fold(ByteArray(0)) { acc, p -> acc + p }
        return ByteBuffer.allocate(8 + body.size).putInt(8 + body.size).put(type.toByteArray(latin1)).put(body).array()
    }

    fun stco(vararg offsets: Long): ByteArray {
        val bb = ByteBuffer.allocate(8 + offsets.size * 4).putInt(0).putInt(offsets.size)
        offsets.forEach { bb.putInt(it.toInt()) }
        return atom("stco", bb.array())
    }

    fun co64(vararg offsets: Long): ByteArray {
        val bb = ByteBuffer.allocate(8 + offsets.size * 8).putInt(0).putInt(offsets.size)
        offsets.forEach { bb.putLong(it) }
        return atom("co64", bb.array())
    }

    fun trak(chunkTable: ByteArray, tkhd: ByteArray = atom("tkhd", ByteArray(84)), mdhd: ByteArray = atom("mdhd", ByteArray(24))) =
        atom("trak", tkhd, atom("mdia", mdhd, atom("minf", atom("stbl", chunkTable))))

    fun xyz(text: String): ByteArray =
        atom(Mp4GpsWriter.XYZ, ByteBuffer.allocate(4).putShort(text.length.toShort()).putShort(0x15C7).array(), text.toByteArray(Charsets.US_ASCII))

    val ftyp: ByteArray = atom("ftyp", "isom".toByteArray(latin1), ByteArray(4), "isommp42".toByteArray(latin1))
    val payload: ByteArray = ByteArray(5000) { (it * 31 % 251).toByte() }
    val mdat: ByteArray = atom("mdat", payload)

    fun <T> withTarget(file: File, block: (RandomAccessTarget) -> T): T {
        val raf = RandomAccessFile(file, "rw")
        return ChannelTarget(raf.channel, raf.channel, listOf(raf)).use(block)
    }

    fun topLevel(bytes: ByteArray) = Mp4Atoms.parseChildren(bytes, 0, bytes.size)

    fun child(bytes: ByteArray, parent: Mp4Atoms.Atom, type: String): Mp4Atoms.Atom? =
        Mp4Atoms.parseChildren(bytes, parent.bodyOffset.toInt(), parent.end.toInt()).firstOrNull { it.type == type }
}
