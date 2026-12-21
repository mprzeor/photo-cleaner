package pl.przeor.photocleaner.timeline.meta

import java.io.IOException
import java.nio.ByteBuffer

/** Builds small synthetic MP4 files for the metadata tests. */
object Mp4Samples {
    const val OLD_TEXT_DATE = "2020-01-01T00:00:00+0000" // 24 chars, same as the written format
    const val CREATION_DATE_KEY = "com.apple.quicktime.creationdate"
    private const val C = "\u00A9"

    class ByteArrayTarget(var data: ByteArray) : RandomAccessTarget {
        override fun size(): Long = data.size.toLong()
        override fun readFully(position: Long, dst: ByteBuffer) {
            if (position + dst.remaining() > data.size) throw IOException("EOF")
            dst.put(data, position.toInt(), dst.remaining())
        }
        override fun writeFully(position: Long, src: ByteBuffer) {
            src.get(data, position.toInt(), src.remaining())
        }
        override fun flush() {}
        override fun close() {}
    }

    fun u32(v: Long): ByteArray = ByteBuffer.allocate(4).putInt(v.toInt()).array()
    fun u64(v: Long): ByteArray = ByteBuffer.allocate(8).putLong(v).array()
    fun full(version: Int): ByteArray = byteArrayOf(version.toByte(), 0, 0, 0)
    fun box(type: String, vararg parts: ByteArray): ByteArray = Mp4Atoms.wrap(type, parts.fold(ByteArray(0)) { a, b -> a + b })
    fun text(s: String): ByteArray = s.toByteArray(Charsets.UTF_8)
    fun dataAtom(value: String): ByteArray = box("data", u32(1), u32(0), text(value))

    private fun keyEntry(name: String) = u32(8L + name.length) + text("mdta") + text(name)

    /** SEF data as Samsung writes it: `SEFH` header, payload, `SEFT` as the very last bytes. */
    private fun sefPayload() = text("SEFH") + ByteArray(8) + text("SEFT")

    /**
     * ftyp + moov + mdat (+ an optional top-level Samsung `sefd` atom). The moov has mvhd/tkhd/mdhd
     * headers, a QuickTime keys-style `meta` with the creation date and the given Android keys, and a
     * `udta` with an iTunes-style `meta/ilst` (`©day` plus optional `©mak`/`©mod`/`©swr`) and, on
     * request, Samsung's `smta` (with `mdln`), a 3GPP `auth` text atom or a `sefd` atom.
     */
    fun file(
        creationSeconds: Long,
        manufacturer: String? = null,
        model: String? = null,
        androidVersion: String? = null,
        utcOffset: String? = null,
        author: String? = null,
        samsungUdta: Boolean = false,
        samsungModel: String? = null,
        sefdInUdta: Boolean = false,
        samsungTrailer: Boolean = false,
        itunesMake: String? = null,
        itunesModel: String? = null,
        itunesSoftware: String? = null,
        /** The textual creation date, in both places a file may have one; null for a file without any. */
        textDate: String? = OLD_TEXT_DATE,
    ): ByteArray {
        val mvhd = box("mvhd", full(0), u32(creationSeconds), u32(creationSeconds), u32(1000), u32(5000), ByteArray(80))
        val tkhd = box("tkhd", full(0), u32(creationSeconds), u32(creationSeconds), u32(1), ByteArray(72))
        val mdhd = box("mdhd", full(1), u64(creationSeconds), u64(creationSeconds), u32(44100), u64(220500), ByteArray(4))
        val trak = box("trak", tkhd, box("mdia", mdhd))
        val hdlr = box("hdlr", full(0), ByteArray(20))

        val keyed = listOfNotNull(
            textDate?.let { CREATION_DATE_KEY to it },
            manufacturer?.let { "com.android.manufacturer" to it },
            model?.let { "com.android.model" to it },
            androidVersion?.let { "com.android.version" to it },
            utcOffset?.let { "samsung.android.utc_offset" to it },
        )
        val keys = box("keys", full(0), u32(keyed.size.toLong()), *keyed.map { keyEntry(it.first) }.toTypedArray())
        val ilst = box("ilst", *keyed.mapIndexed { i, (_, v) -> box(Mp4Atoms.typeFromInt(i + 1), dataAtom(v)) }.toTypedArray())
        val qtMeta = box("meta", hdlr, keys, ilst) // QuickTime: plain box

        val itunesEntries = listOfNotNull(
            textDate?.let { "${C}day" to it },
            "${C}nam" to "short",
            itunesMake?.let { "${C}mak" to it },
            itunesModel?.let { "${C}mod" to it },
            itunesSoftware?.let { "${C}swr" to it },
        )
        val itunesMeta = box("meta", full(0), hdlr, box("ilst", *itunesEntries.map { (k, v) -> box(k, dataAtom(v)) }.toTypedArray()))
        val udtaParts = ArrayList<ByteArray>()
        udtaParts += itunesMeta
        if (samsungUdta) {
            val smtaKids = listOfNotNull(samsungModel?.let { box("mdln", text(it)) }, box("saut", ByteArray(4)))
            udtaParts += box("smta", full(0), *smtaKids.toTypedArray())
        }
        // 3GPP user-data text: version/flags, packed ISO-639 language ("und"), NUL-terminated UTF-8.
        if (author != null) udtaParts += box("auth", full(0), byteArrayOf(0x15, 0xC7.toByte()), text(author), ByteArray(1))
        if (sefdInUdta) udtaParts += box("sefd", sefPayload())
        val udta = box("udta", *udtaParts.toTypedArray())

        val moov = box("moov", mvhd, trak, qtMeta, udta)
        val ftyp = box("ftyp", text("isom"), u32(0), text("isom"))
        val mdat = box("mdat", ByteArray(32) { it.toByte() })
        val sefd = if (samsungTrailer) box("sefd", sefPayload()) else ByteArray(0)
        return ftyp + moov + mdat + sefd
    }
}
