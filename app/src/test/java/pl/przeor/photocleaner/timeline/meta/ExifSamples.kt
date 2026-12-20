package pl.przeor.photocleaner.timeline.meta

import pl.przeor.photocleaner.timeline.meta.ExifDateFields.Field
import pl.przeor.photocleaner.timeline.meta.Mp4Samples.box
import pl.przeor.photocleaner.timeline.meta.Mp4Samples.full
import pl.przeor.photocleaner.timeline.meta.Mp4Samples.text
import pl.przeor.photocleaner.timeline.meta.Mp4Samples.u32
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Builds small synthetic EXIF blocks and the JPEG / HEIF files around them. */
object ExifSamples {
    const val OLD_DATE = "2020:01:02 03:04:05"
    const val OLD_OFFSET = "+01:00"

    /** One directory entry; [count] defaults to the text plus its terminating NUL. */
    class Entry(val tag: Int, val value: String, val count: Int = value.length + 1, val type: Int = 2)

    val FULL_EXIF = listOf(
        Entry(0x9003, OLD_DATE), Entry(0x9004, OLD_DATE),
        Entry(0x9010, OLD_OFFSET), Entry(0x9011, OLD_OFFSET), Entry(0x9012, OLD_OFFSET),
        Entry(0x9290, "12"), Entry(0x9291, "123"), Entry(0x9292, "123456"),
    )

    /** TIFF header, IFD0 with [ifd0] (plus the pointer to the Exif IFD), the Exif IFD with [exif], then the long values. */
    fun tiff(
        littleEndian: Boolean = true,
        ifd0: List<Entry> = listOf(Entry(0x010F, "samsung"), Entry(0x0132, OLD_DATE)),
        exif: List<Entry>? = FULL_EXIF,
    ): ByteArray {
        val ifd0Entries = ifd0.size + if (exif != null) 1 else 0
        val exifOffset = 8 + 2 + 12 * ifd0Entries + 4
        val dataStart = exifOffset + if (exif != null) 2 + 12 * exif.size + 4 else 0
        val all = ifd0 + exif.orEmpty()
        val bb = ByteBuffer.allocate(dataStart + all.filter { it.count > 4 }.sumOf { it.count })
            .order(if (littleEndian) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN)
        bb.put((if (littleEndian) "II" else "MM").toByteArray(Charsets.US_ASCII)).putShort(42).putInt(8)
        var dataPos = dataStart
        fun put(entry: Entry) {
            bb.putShort(entry.tag.toShort()).putShort(entry.type.toShort()).putInt(entry.count)
            val bytes = entry.value.toByteArray(Charsets.US_ASCII).copyOf(entry.count)
            if (entry.count <= 4) {
                bb.put(bytes.copyOf(4))
            } else {
                bb.putInt(dataPos)
                val here = bb.position()
                bb.position(dataPos)
                bb.put(bytes)
                bb.position(here)
                dataPos += entry.count
            }
        }
        bb.putShort(ifd0Entries.toShort())
        ifd0.forEach(::put)
        if (exif != null) bb.putShort(0x8769.toShort()).putShort(4).putInt(1).putInt(exifOffset)
        bb.putInt(0)
        if (exif != null) {
            bb.putShort(exif.size.toShort())
            exif.forEach(::put)
            bb.putInt(0)
        }
        return bb.array()
    }

    /** The text of [field] in a TIFF block (without the terminating NUL), or null when the field is absent. */
    fun textOf(tiff: ByteArray, field: Field): String? =
        ExifDateFields.locate(tiff).firstOrNull { it.field == field }
            ?.let { String(tiff, it.position, it.count, Charsets.US_ASCII).trimEnd('\u0000') }

    private fun bytes(s: String) = s.toByteArray(Charsets.ISO_8859_1)

    /** SOI, JFIF, optional XMP, the EXIF segment (optionally after a fill byte), a table, scan data, EOI and a trailer. */
    fun jpeg(tiff: ByteArray?, xmpFirst: Boolean = false, fillByte: Boolean = false): ByteArray {
        val out = ByteArrayOutputStream()
        fun segment(marker: Int, payload: ByteArray) {
            out.write(0xFF)
            out.write(marker)
            out.write((payload.size + 2) shr 8)
            out.write((payload.size + 2) and 0xFF)
            out.write(payload)
        }
        out.write(0xFF)
        out.write(0xD8)
        segment(0xE0, bytes("JFIF\u0000") + ByteArray(9))
        if (xmpFirst) segment(0xE1, bytes("http://ns.adobe.com/xap/1.0/\u0000<x:xmpmeta/>"))
        if (fillByte) out.write(0xFF)
        if (tiff != null) segment(0xE1, bytes("Exif\u0000\u0000") + tiff)
        segment(0xDB, ByteArray(65) { it.toByte() })
        segment(0xDA, ByteArray(10))
        out.write(ByteArray(64) { (it * 3).toByte() }) // "compressed image data"
        out.write(0xFF)
        out.write(0xD9)
        out.write(bytes("SEFH....SEFT")) // Samsung appends data after the end of the image
        return out.toByteArray()
    }

    private fun u16(v: Int): ByteArray = byteArrayOf((v shr 8).toByte(), v.toByte())

    /**
     * ftyp + meta (hdlr, iinf, iloc, optional idat) + mdat. Item 1 is the image, item 2 the Exif item
     * (`tiff header offset`, `Exif\0\0`, TIFF). [ilocVersion] 0 addresses it through a base offset,
     * 1 through an extent offset; with [inIdat] it lives in the `idat` box (construction method 1).
     */
    fun heif(tiff: ByteArray?, ilocVersion: Int = 1, inIdat: Boolean = false): ByteArray {
        val ftyp = box("ftyp", text("heic"), u32(0), text("mif1heic"))
        val exifItem = if (tiff != null) u32(6) + bytes("Exif\u0000\u0000") + tiff else ByteArray(0)
        val image = ByteArray(40) { 7 }
        fun meta(exifOffset: Long): ByteArray {
            val hdlr = box("hdlr", full(0), u32(0), text("pict"), ByteArray(12), ByteArray(1))
            val infes = ArrayList<ByteArray>()
            infes += box("infe", byteArrayOf(2, 0, 0, 0), u16(1), u16(0), text("hvc1"), ByteArray(1))
            if (tiff != null) infes += box("infe", byteArrayOf(2, 0, 0, 0), u16(2), u16(0), text("Exif"), ByteArray(1))
            val iinf = box("iinf", full(0), u16(infes.size), *infes.toTypedArray())
            val items = ArrayList<ByteArray>()
            if (ilocVersion == 0) {
                items += u16(1) + u16(0) + u32(0) + u16(1) + u32(0) + u32(image.size.toLong())
                if (tiff != null) items += u16(2) + u16(0) + u32(exifOffset) + u16(1) + u32(0) + u32(exifItem.size.toLong())
            } else {
                items += u16(1) + u16(0) + u16(0) + u16(1) + u32(0) + u32(image.size.toLong())
                if (tiff != null) {
                    items += u16(2) + u16(if (inIdat) 1 else 0) + u16(0) + u16(1) + u32(exifOffset) + u32(exifItem.size.toLong())
                }
            }
            val sizes = if (ilocVersion == 0) byteArrayOf(0x44, 0x40) else byteArrayOf(0x44, 0x00)
            val iloc = box("iloc", byteArrayOf(ilocVersion.toByte(), 0, 0, 0), sizes, u16(items.size), *items.toTypedArray())
            val idat = if (inIdat) box("idat", exifItem) else ByteArray(0)
            return box("meta", full(0), hdlr, iinf, iloc, idat)
        }
        val metaSize = meta(0).size
        val exifOffset = if (inIdat) 0L else (ftyp.size + metaSize + 8 + image.size).toLong()
        val mdat = box("mdat", image, if (inIdat) ByteArray(0) else exifItem)
        return ftyp + meta(exifOffset) + mdat
    }
}
