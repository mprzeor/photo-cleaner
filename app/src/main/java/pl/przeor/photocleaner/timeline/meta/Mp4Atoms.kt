package pl.przeor.photocleaner.timeline.meta

import java.io.IOException
import java.nio.ByteBuffer

/** ISO BMFF (MP4/MOV/3GP) atom parsing used by the date reader/writer. */
object Mp4Atoms {
    val LATIN1 = Charsets.ISO_8859_1

    data class Atom(val type: String, val offset: Long, val size: Long, val headerSize: Int) {
        val end: Long get() = offset + size
        val bodyOffset: Long get() = offset + headerSize
        val bodySize: Long get() = size - headerSize
    }

    /** The top-level atoms of a file together with its loaded `moov` buffer. */
    class Loaded(val atoms: List<Atom>, val moov: ByteArray) {
        val topLevelTypes: Set<String> get() = atoms.mapTo(HashSet()) { it.type }
    }

    /** Parses the top level of [target] and loads its `moov` atom; null when there is none or it exceeds [maxBytes]. */
    fun load(target: RandomAccessTarget, maxBytes: Long = 64L * 1024 * 1024): Loaded? {
        val atoms = parseFile(target, 0L, target.size())
        val moov = atoms.firstOrNull { it.type == "moov" } ?: return null
        if (moov.size > maxBytes) return null
        return Loaded(atoms, readBytes(target, moov.offset, moov.size.toInt()))
    }

    /**
     * Top-level atoms of [target] in the byte range [start, end). Anything after the last valid
     * atom that is not an atom (e.g. a raw trailer some cameras append) ends the list quietly,
     * as Android's own extractor does.
     */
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
                if (result.isNotEmpty()) break
                throw IOException("Damaged file structure (atom '$type' at offset $pos)")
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
                    if (end - pos < 16) throw IOException("Damaged atom '$type'")
                    size = bb.getLong(pos + 8)
                    headerSize = 16
                }
                0L -> size = (end - pos).toLong()
            }
            if (size < headerSize || pos + size > end) throw IOException("Damaged atom '$type' (size $size)")
            result += Atom(type, pos.toLong(), size, headerSize)
            pos += size.toInt()
        }
        return result
    }

    fun children(buf: ByteArray, parent: Atom): List<Atom> =
        parseChildren(buf, parent.bodyOffset.toInt(), parent.end.toInt())

    /** Like [children] but returns an empty list for atoms whose body is not a list of atoms. */
    fun childrenOrEmpty(buf: ByteArray, parent: Atom): List<Atom> =
        runCatching { children(buf, parent) }.getOrDefault(emptyList())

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

    /** The whole `moov` atom of [target] as a buffer, or null when absent or larger than [maxBytes]. */
    fun readMoov(target: RandomAccessTarget, maxBytes: Long = 64L * 1024 * 1024): ByteArray? = load(target, maxBytes)?.moov

    /** The 4-character atom type whose big-endian value is [value] (QuickTime `ilst` entries are numbered this way). */
    fun typeFromInt(value: Int): String = String(ByteBuffer.allocate(4).putInt(value).array(), LATIN1)

    /** Big-endian value of a 4-character atom type (inverse of [typeFromInt]). */
    fun typeAsInt(type: String): Int = ByteBuffer.wrap(type.toByteArray(LATIN1)).int

    /** Children of a `meta` atom: a full box (4 bytes version/flags) in ISO files, a plain box in QuickTime files. */
    fun metaChildren(buf: ByteArray, meta: Atom): List<Atom> {
        val plain = runCatching { parseChildren(buf, meta.bodyOffset.toInt(), meta.end.toInt()) }.getOrNull()
        if (plain != null && plain.firstOrNull()?.type == "hdlr") return plain
        val full = runCatching { parseChildren(buf, meta.bodyOffset.toInt() + 4, meta.end.toInt()) }.getOrNull()
        if (full != null && full.firstOrNull()?.type == "hdlr") return full
        return emptyList()
    }

    /** Key names of a QuickTime `keys` atom in order (`ilst` entry index 1 is element 0). */
    fun keyNames(buf: ByteArray, keys: Atom): List<String> {
        val bb = ByteBuffer.wrap(buf)
        val end = keys.end.toInt()
        var pos = keys.bodyOffset.toInt() + 4 // version + flags
        if (end - pos < 4) return emptyList()
        val count = bb.getInt(pos)
        pos += 4
        val names = ArrayList<String>()
        repeat(count) {
            if (end - pos < 8) return names
            val size = bb.getInt(pos)
            if (size < 8 || pos + size > end) return names
            names += String(buf, pos + 8, size - 8, Charsets.UTF_8)
            pos += size
        }
        return names
    }

    /** UTF-8 text of a `data` atom (type indicator 1), or null for anything else. */
    fun textPayload(buf: ByteArray, data: Atom): String? {
        if (data.type != "data" || data.bodySize < 8) return null
        val body = data.bodyOffset.toInt()
        if ((ByteBuffer.wrap(buf).getInt(body) and 0x00FFFFFF) != 1) return null
        return String(buf, body + 8, (data.bodySize - 8).toInt(), Charsets.UTF_8)
    }

    /** All keyed text values under `moov/meta` (QuickTime keys style), e.g. `com.android.manufacturer` → `samsung`. */
    fun keyedStrings(buf: ByteArray, moovAtom: Atom): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        for (meta in children(buf, moovAtom)) {
            if (meta.type != "meta") continue
            val kids = metaChildren(buf, meta)
            val keys = kids.firstOrNull { it.type == "keys" } ?: continue
            val ilst = kids.firstOrNull { it.type == "ilst" } ?: continue
            val names = keyNames(buf, keys)
            for (entry in childrenOrEmpty(buf, ilst)) {
                val name = names.getOrNull(typeAsInt(entry.type) - 1) ?: continue
                val value = childrenOrEmpty(buf, entry).firstNotNullOfOrNull { textPayload(buf, it) } ?: continue
                result.putIfAbsent(name, value)
            }
        }
        return result
    }

    /**
     * iTunes-style text entries under every `udta/meta/ilst` that has no `keys` atom, e.g. `©mak` → `Apple`
     * (old iPhones and many cameras write maker, model and software this way).
     */
    fun itunesStrings(buf: ByteArray, moovAtom: Atom): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        for (udta in children(buf, moovAtom)) {
            if (udta.type != "udta") continue
            for (meta in childrenOrEmpty(buf, udta)) {
                if (meta.type != "meta") continue
                val kids = metaChildren(buf, meta)
                if (kids.any { it.type == "keys" }) continue // keyed style: see keyedStrings
                val ilst = kids.firstOrNull { it.type == "ilst" } ?: continue
                for (entry in childrenOrEmpty(buf, ilst)) {
                    val value = childrenOrEmpty(buf, entry).firstNotNullOfOrNull { textPayload(buf, it) } ?: continue
                    result.putIfAbsent(entry.type, value)
                }
            }
        }
        return result
    }

    /**
     * Text of a `udta` text atom such as `auth` or `©mak`, in either the 3GPP form (version/flags,
     * language, NUL-terminated UTF-8 or UTF-16 string) or the classic QuickTime form (16-bit length,
     * language, text). Null when the body does not look like text.
     */
    fun udtaText(buf: ByteArray, atom: Atom): String? {
        val start = atom.bodyOffset.toInt()
        val len = atom.bodySize.toInt()
        if (len <= 0) return null
        val bb = ByteBuffer.wrap(buf)
        if (len >= 6 && bb.getInt(start) == 0) return decodeText(buf, start + 6, len - 6)
        if (len >= 4 && (bb.getShort(start).toInt() and 0xFFFF) == len - 4) return decodeText(buf, start + 4, len - 4)
        return decodeText(buf, start, len)
    }

    /** The NUL-terminated string of at most [max] bytes at [start], or null when empty or not printable. */
    fun nulString(buf: ByteArray, start: Int, max: Int): String? {
        if (start < 0 || start >= buf.size || max <= 0) return null
        return decodeText(buf, start, minOf(max, buf.size - start))
    }

    /** UTF-8 (or BOM-marked UTF-16) text up to the first NUL; null when empty or not plain printable text. */
    private fun decodeText(buf: ByteArray, start: Int, len: Int): String? {
        if (len <= 0 || start + len > buf.size) return null
        val b0 = buf[start].toInt() and 0xFF
        val b1 = if (len >= 2) buf[start + 1].toInt() and 0xFF else -1
        val utf16 = (b0 == 0xFE && b1 == 0xFF) || (b0 == 0xFF && b1 == 0xFE)
        val text = String(buf, start, len, if (utf16) Charsets.UTF_16 else Charsets.UTF_8)
        val clean = text.substringBefore('\u0000').trim()
        return clean.takeIf { it.isNotEmpty() && it.none { c -> c.isISOControl() || c == '\uFFFD' } }
    }

    private fun readType(buf: ByteBuffer): String {
        val bytes = ByteArray(4)
        buf.get(bytes)
        return String(bytes, LATIN1)
    }
}
