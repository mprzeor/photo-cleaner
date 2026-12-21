package pl.przeor.photocleaner.timeline.meta

import pl.przeor.photocleaner.timeline.meta.Mp4Atoms.Atom
import java.io.IOException

/** Position of a photo's EXIF data (a TIFF structure) inside its file. */
data class TiffBlock(val offset: Long, val length: Int)

/**
 * Finds the EXIF block of a photo without decoding the image: the `Exif` APP1 segment of a JPEG,
 * or the `Exif` item of a HEIF container (HEIC, AVIF), which the `iinf` and `iloc` boxes of the
 * `meta` box point to. Returns null when the file has no EXIF block that can be addressed as one
 * contiguous range; throws [IOException] only for I/O failures and damaged containers.
 */
object ExifLocator {
    private const val MAX_TIFF_BYTES = 16L * 1024 * 1024
    private const val MAX_META_BYTES = 16L * 1024 * 1024
    private const val MAX_JPEG_SEGMENTS = 4096
    private val EXIF_HEADER = "Exif\u0000\u0000".toByteArray(Charsets.ISO_8859_1)

    fun inJpeg(target: RandomAccessTarget): TiffBlock? {
        val size = target.size()
        if (size < 4) return null
        val soi = Mp4Atoms.readBytes(target, 0, 2)
        if (u8(soi, 0) != 0xFF || u8(soi, 1) != 0xD8) return null
        var pos = 2L
        repeat(MAX_JPEG_SEGMENTS) {
            if (pos + 4 > size) return null
            val head = Mp4Atoms.readBytes(target, pos, 4)
            if (u8(head, 0) != 0xFF) return null
            val marker = u8(head, 1)
            when {
                marker == 0xFF -> { // fill byte before a marker
                    pos += 1
                    return@repeat
                }
                // Start of the image data (or a broken stream): EXIF always comes before it.
                marker == 0xDA || marker == 0xD9 || marker == 0x00 -> return null
                marker in 0xD0..0xD7 || marker == 0x01 -> { // markers without a length
                    pos += 2
                    return@repeat
                }
            }
            val length = (u8(head, 2) shl 8) or u8(head, 3) // counts its own two bytes
            if (length < 2 || pos + 2 + length > size) return null
            if (marker == 0xE1 && length >= 2 + EXIF_HEADER.size + 8) {
                val id = Mp4Atoms.readBytes(target, pos + 4, EXIF_HEADER.size)
                if (id.contentEquals(EXIF_HEADER)) {
                    return TiffBlock(pos + 4 + EXIF_HEADER.size, length - 2 - EXIF_HEADER.size)
                }
            }
            pos += 2 + length
        }
        return null
    }

    fun inHeif(target: RandomAccessTarget): TiffBlock? {
        val size = target.size()
        val top = Mp4Atoms.parseFile(target, 0L, size)
        if (top.firstOrNull()?.type != "ftyp") return null
        val meta = top.firstOrNull { it.type == "meta" } ?: return null
        if (meta.size > MAX_META_BYTES) return null
        val buf = Mp4Atoms.readBytes(target, meta.offset, meta.size.toInt())
        val metaAtom = Mp4Atoms.parseChildren(buf, 0, buf.size).firstOrNull() ?: return null
        val children = Mp4Atoms.metaChildren(buf, metaAtom)
        val iinf = children.firstOrNull { it.type == "iinf" } ?: return null
        val iloc = children.firstOrNull { it.type == "iloc" } ?: return null
        val exifId = exifItemId(buf, iinf) ?: return null
        val location = itemLocation(buf, iloc, exifId) ?: return null

        val itemOffset = when (location.method) {
            0 -> location.offset // absolute file offset
            1 -> { // relative to the payload of the `idat` box inside `meta`
                val idat = children.firstOrNull { it.type == "idat" } ?: return null
                meta.offset + idat.bodyOffset + location.offset
            }
            else -> return null
        }
        // ExifDataBlock: a 32-bit offset to the TIFF header, then the payload (usually "Exif\0\0" + TIFF).
        if (location.length < 4 + 8 || itemOffset < 0 || itemOffset + location.length > size) return null
        val tiffHeaderOffset = u32(Mp4Atoms.readBytes(target, itemOffset, 4), 0)
        val tiffLength = location.length - 4 - tiffHeaderOffset
        if (tiffLength < 8 || tiffLength > MAX_TIFF_BYTES) return null
        return TiffBlock(itemOffset + 4 + tiffHeaderOffset, tiffLength.toInt())
    }

    /** ID of the item whose type is `Exif` in an `iinf` box, or null. */
    private fun exifItemId(buf: ByteArray, iinf: Atom): Long? {
        val reader = Reader(buf, iinf.bodyOffset.toInt(), iinf.end.toInt())
        val version = reader.u8()
        reader.skip(3)
        if (version == 0) reader.u16() else reader.u32() // entry count; the entries are plain boxes
        for (infe in Mp4Atoms.parseChildren(buf, reader.position, iinf.end.toInt())) {
            if (infe.type != "infe") continue
            val entry = Reader(buf, infe.bodyOffset.toInt(), infe.end.toInt())
            val entryVersion = entry.u8()
            entry.skip(3)
            val id = when (entryVersion) {
                2 -> entry.u16().toLong()
                3 -> entry.u32()
                else -> continue // versions 0 and 1 carry no item type
            }
            entry.skip(2) // item_protection_index
            if (entry.fourCc() == "Exif") return id
        }
        return null
    }

    private class ItemLocation(val method: Int, val offset: Long, val length: Long)

    /** Where the single extent of item [wantedId] lives, or null when it is split, external or missing. */
    private fun itemLocation(buf: ByteArray, iloc: Atom, wantedId: Long): ItemLocation? {
        val reader = Reader(buf, iloc.bodyOffset.toInt(), iloc.end.toInt())
        val version = reader.u8()
        reader.skip(3)
        val sizes = reader.u8()
        val offsetSize = sizes shr 4
        val lengthSize = sizes and 0x0F
        val more = reader.u8()
        val baseOffsetSize = more shr 4
        val hasMethod = version == 1 || version == 2
        val indexSize = if (hasMethod) more and 0x0F else 0
        val itemCount = if (version < 2) reader.u16().toLong() else reader.u32()
        for (i in 0 until itemCount) {
            val id = if (version < 2) reader.u16().toLong() else reader.u32()
            val method = if (hasMethod) reader.u16() and 0x0F else 0
            val dataReference = reader.u16()
            val baseOffset = reader.unsigned(baseOffsetSize)
            val extentCount = reader.u16()
            var firstOffset = 0L
            var firstLength = 0L
            for (extent in 0 until extentCount) {
                if (indexSize > 0) reader.unsigned(indexSize)
                val extentOffset = reader.unsigned(offsetSize)
                val extentLength = reader.unsigned(lengthSize)
                if (extent == 0) {
                    firstOffset = extentOffset
                    firstLength = extentLength
                }
            }
            if (id == wantedId) {
                if (dataReference != 0 || extentCount != 1 || firstLength <= 0) return null
                return ItemLocation(method, baseOffset + firstOffset, firstLength)
            }
        }
        return null
    }

    private fun u8(buf: ByteArray, index: Int): Int = buf[index].toInt() and 0xFF

    private fun u32(buf: ByteArray, index: Int): Long =
        (u8(buf, index).toLong() shl 24) or (u8(buf, index + 1).toLong() shl 16) or
            (u8(buf, index + 2).toLong() shl 8) or u8(buf, index + 3).toLong()

    /** Bounds-checked big-endian reader over `buf[position, end)`. */
    private class Reader(private val buf: ByteArray, var position: Int, private val end: Int) {
        private fun need(count: Int) {
            if (count < 0 || position + count > end) throw IOException("Damaged HEIF item table")
        }

        fun skip(count: Int) {
            need(count)
            position += count
        }

        fun u8(): Int {
            need(1)
            return buf[position++].toInt() and 0xFF
        }

        fun u16(): Int = unsigned(2).toInt()

        fun u32(): Long = unsigned(4)

        /** An unsigned big-endian integer of [bytes] bytes (0 to 8); a 0-byte field reads as 0. */
        fun unsigned(bytes: Int): Long {
            if (bytes > 8) throw IOException("Damaged HEIF item table")
            need(bytes)
            var value = 0L
            repeat(bytes) { value = (value shl 8) or (buf[position++].toLong() and 0xFF) }
            return value
        }

        fun fourCc(): String {
            need(4)
            return String(buf, position, 4, Charsets.ISO_8859_1).also { position += 4 }
        }
    }
}
