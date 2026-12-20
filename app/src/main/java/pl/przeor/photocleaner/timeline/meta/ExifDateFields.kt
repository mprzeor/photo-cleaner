package pl.przeor.photocleaner.timeline.meta

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Instant
import java.time.ZoneId

/**
 * The date-related EXIF fields inside a TIFF block, and how to overwrite them without moving a
 * byte: every value keeps its length, so the rest of the file stays exactly as it was.
 */
object ExifDateFields {
    enum class Kind { DATE, OFFSET, SUBSEC }

    /** The date fields are listed in the order the reader prefers them. */
    enum class Field(val tag: Int, val inExifIfd: Boolean, val kind: Kind) {
        DATE_TIME_ORIGINAL(0x9003, true, Kind.DATE),
        DATE_TIME_DIGITIZED(0x9004, true, Kind.DATE),
        DATE_TIME(0x0132, false, Kind.DATE),
        OFFSET_TIME_ORIGINAL(0x9011, true, Kind.OFFSET),
        OFFSET_TIME_DIGITIZED(0x9012, true, Kind.OFFSET),
        OFFSET_TIME(0x9010, true, Kind.OFFSET),
        SUBSEC_TIME_ORIGINAL(0x9291, true, Kind.SUBSEC),
        SUBSEC_TIME_DIGITIZED(0x9292, true, Kind.SUBSEC),
        SUBSEC_TIME(0x9290, true, Kind.SUBSEC),
    }

    private val DATE_WITH_OFFSET = listOf(
        Field.DATE_TIME_ORIGINAL to Field.OFFSET_TIME_ORIGINAL,
        Field.DATE_TIME_DIGITIZED to Field.OFFSET_TIME_DIGITIZED,
        Field.DATE_TIME to Field.OFFSET_TIME,
    )

    private const val TYPE_ASCII = 2
    private const val TAG_EXIF_IFD = 0x8769
    private const val MAX_ENTRIES = 4096
    private const val MAX_COUNT = 256L

    /**
     * One field found in the block: where its value bytes start (relative to the block) and how many
     * there are. [ascii] is false for a field stored in a form that cannot be overwritten as text.
     */
    data class Located(val field: Field, val position: Int, val count: Int, val ascii: Boolean)

    /** Bytes to write at [position] (relative to the block). */
    class Patch(val position: Int, val bytes: ByteArray)

    /**
     * The overwrites that set the new date.
     *
     * [zoneStored]: the date the reader uses has its `OffsetTime*` field, so the zone is written too.
     * [exact]: reading the file back yields exactly the requested instant, either because the zone
     * is stored or because the reader's fallback (the device zone) has the same offset.
     */
    class Plan(val patches: List<Patch>, val zoneStored: Boolean, val exact: Boolean)

    /** The date fields of a TIFF block (EXIF layout: IFD0 plus the Exif sub-IFD it points to). */
    fun locate(tiff: ByteArray): List<Located> {
        if (tiff.size < 8) throw IOException("EXIF block too short")
        val order = when {
            tiff[0] == 'I'.code.toByte() && tiff[1] == 'I'.code.toByte() -> ByteOrder.LITTLE_ENDIAN
            tiff[0] == 'M'.code.toByte() && tiff[1] == 'M'.code.toByte() -> ByteOrder.BIG_ENDIAN
            else -> throw IOException("Not an EXIF block (no TIFF header)")
        }
        val bb = ByteBuffer.wrap(tiff).order(order)
        if ((bb.getShort(2).toInt() and 0xFFFF) != 42) throw IOException("Not an EXIF block (no TIFF header)")
        val result = ArrayList<Located>()
        val exifIfd = readIfd(bb, u32(bb, 4), inExifIfd = false, out = result)
        if (exifIfd != null) readIfd(bb, exifIfd, inExifIfd = true, out = result)
        return result
    }

    /** Collects the wanted fields of one directory into [out]; returns the Exif sub-IFD offset when this one points to it. */
    private fun readIfd(bb: ByteBuffer, offset: Long, inExifIfd: Boolean, out: MutableList<Located>): Long? {
        val size = bb.capacity()
        if (offset < 8 || offset + 2 > size) throw IOException("EXIF directory outside the block")
        val start = offset.toInt()
        val entries = bb.getShort(start).toInt() and 0xFFFF
        if (entries > MAX_ENTRIES || start + 2L + 12L * entries > size) throw IOException("Damaged EXIF directory")
        var exifIfd: Long? = null
        for (i in 0 until entries) {
            val entry = start + 2 + 12 * i
            val tag = bb.getShort(entry).toInt() and 0xFFFF
            val type = bb.getShort(entry + 2).toInt() and 0xFFFF
            val count = u32(bb, entry + 4)
            if (!inExifIfd && tag == TAG_EXIF_IFD) {
                exifIfd = u32(bb, entry + 8)
                continue
            }
            val field = Field.entries.firstOrNull { it.tag == tag && it.inExifIfd == inExifIfd } ?: continue
            if (out.any { it.field == field }) continue // a duplicate: readers use the first
            if (type != TYPE_ASCII || count <= 0 || count > MAX_COUNT) {
                out += Located(field, entry + 8, 0, ascii = false)
                continue
            }
            // Values of up to four bytes sit in the entry itself; longer ones are referenced by offset.
            val position = if (count <= 4) (entry + 8).toLong() else u32(bb, entry + 8)
            if (position < 8 || position + count > size) throw IOException("EXIF value outside the block")
            out += Located(field, position.toInt(), count.toInt(), ascii = true)
        }
        return exifIfd
    }

    /**
     * How to set the date to [epochMillis], shown as local time in [zone], by overwriting the fields
     * [located] in [tiff]. Null when there is no date field to overwrite, or when a field that is
     * present cannot take the new value at its current length (it would be left contradicting the rest).
     * [deviceZone] is the zone a reader assumes for a date that has no offset field.
     */
    fun plan(tiff: ByteArray, located: List<Located>, epochMillis: Long, zone: ZoneId, deviceZone: ZoneId): Plan? {
        val present = located.associateBy { it.field }
        val (_, primaryOffset) = DATE_WITH_OFFSET.firstOrNull { it.first in present } ?: return null
        val date = Parsers.formatExifDate(epochMillis, zone).toByteArray(Charsets.US_ASCII)
        val offset = Parsers.formatExifOffset(epochMillis, zone).toByteArray(Charsets.US_ASCII)
        val patches = ArrayList<Patch>()
        for (item in located) {
            if (!item.ascii) return null
            val bytes = when (item.field.kind) {
                Kind.DATE -> fit(date, item.count)
                Kind.OFFSET -> fit(offset, item.count)
                Kind.SUBSEC -> zeroedDigits(tiff, item)
            } ?: return null
            patches += Patch(item.position, bytes)
        }
        val zoneStored = primaryOffset in present
        val local = Instant.ofEpochMilli(epochMillis).atZone(zone).toLocalDateTime()
        val exact = zoneStored || local.atZone(deviceZone).toEpochSecond() == Math.floorDiv(epochMillis, 1000L)
        return Plan(patches, zoneStored, exact)
    }

    /** [value] as a field of [count] bytes: as is, or followed by the terminating NUL; null when it does not fit exactly. */
    private fun fit(value: ByteArray, count: Int): ByteArray? = when (count) {
        value.size -> value
        value.size + 1 -> value + 0
        else -> null
    }

    /** The sub-second digits replaced by zeros (the new date is a whole second); the length is kept. */
    private fun zeroedDigits(tiff: ByteArray, item: Located): ByteArray {
        val bytes = tiff.copyOfRange(item.position, item.position + item.count)
        for (i in bytes.indices) {
            if (bytes[i] == 0.toByte()) break
            bytes[i] = '0'.code.toByte()
        }
        return bytes
    }

    private fun u32(bb: ByteBuffer, index: Int): Long = bb.getInt(index).toLong() and 0xFFFFFFFFL
}
