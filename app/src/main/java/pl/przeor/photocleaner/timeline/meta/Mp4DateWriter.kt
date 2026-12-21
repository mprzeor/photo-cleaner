package pl.przeor.photocleaner.timeline.meta

import pl.przeor.photocleaner.timeline.meta.Mp4Atoms.Atom
import java.io.IOException
import java.nio.ByteBuffer
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Reads and writes the capture date of an MP4/MOV/3GP file.
 *
 * The date is the `creation_time` of the `mvhd` header (what Android's MediaMetadataRetriever and
 * gallery apps report). Writing updates `creation_time` and `modification_time` of `mvhd`, every
 * `tkhd` and every `mdhd`. The fields are fixed-size, so the patch is done in place and the file
 * layout does not change. When the file also carries a textual QuickTime date
 * (`com.apple.quicktime.creationdate` or iTunes `©day`), that string is rewritten too, in the form
 * and length it already has (see [inFormOf]), so the two never disagree. Samsung phones store the
 * recording zone in the `samsung.android.utc_offset` key (`+0100`); it is read as the file's zone
 * and rewritten with the new zone's offset, in the same format, whenever the date changes.
 *
 * The zone the file names for its date is that of the textual date, else Samsung's key
 * ([Mp4Dates.offset]). A textual date in UTC (`…Z`) has no room for another offset, and one in a
 * form this writer does not know is left alone: the file then still names its old zone, which
 * [namedZone] tells.
 */
object Mp4DateWriter {
    /** Seconds between the MP4 epoch (1904-01-01 UTC) and the Unix epoch (1970-01-01 UTC). */
    const val EPOCH_DELTA_SECONDS = 2_082_844_800L
    private const val MAX_IN_MEMORY = 64L * 1024 * 1024
    private const val APPLE_CREATION_DATE_KEY = "com.apple.quicktime.creationdate"
    private const val ITUNES_DAY = "©day"
    private const val SAMSUNG_UTC_OFFSET_KEY = "samsung.android.utc_offset"
    private val COMPACT_OFFSET = Regex("[+-]\\d{4}")
    private val COLON_OFFSET = Regex("[+-]\\d{2}:\\d{2}")
    private val TEXT_DATE = Regex("""\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(\.\d{1,9})?(Z|[+-]\d{2}:?\d{2})""")
    private val TEXT_DATE_LOCAL = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")
    private val TEXT_DATE_COMPACT_OFFSET = DateTimeFormatter.ofPattern("xx")
    private val TEXT_DATE_COLON_OFFSET = DateTimeFormatter.ofPattern("xxx")
    private val MIN_PLAUSIBLE_MILLIS =
        LocalDate.of(Parsers.MIN_PLAUSIBLE_YEAR, 1, 1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

    fun toMp4Seconds(epochMillis: Long): Long = Math.floorDiv(epochMillis, 1000L) + EPOCH_DELTA_SECONDS

    fun fromMp4Seconds(seconds: Long): Long = (seconds - EPOCH_DELTA_SECONDS) * 1000L

    /**
     * Binary `mvhd` creation time (UTC), the textual QuickTime creation date (carries the zone) and the
     * raw Samsung `samsung.android.utc_offset` value (the zone `mvhd` was recorded in, e.g. `+0100`), if any.
     */
    data class Mp4Dates(val creationMillis: Long?, val textDate: String?, val utcOffset: String? = null) {
        /** The zone the file names for its date: that of the textual date, else Samsung's key; null when it names none. */
        val offset: ZoneOffset? get() = Parsers.parseOffsetDateTime(textDate)?.offset ?: Parsers.parseVideoOffset(utcOffset)
    }

    /** Both dates of the file, or null when it has no `moov` atom. */
    fun readDates(target: RandomAccessTarget): Mp4Dates? = Mp4Atoms.readMoov(target, MAX_IN_MEMORY)?.let { datesFrom(it) }

    /** Both dates from an already loaded `moov` buffer. */
    fun datesFrom(moov: ByteArray): Mp4Dates = Mp4Dates(readCreationTime(moov), readTextDate(moov), readUtcOffset(moov))

    /** The `mvhd` creation time of the file as epoch millis, or null when absent, zero or implausible. */
    fun readCreationTime(target: RandomAccessTarget): Long? = readDates(target)?.creationMillis

    /**
     * Writes the date and returns the fields it changed, so the write can be taken back exactly.
     * [apply] carries the write out; pass [SafePatch.applier] when [target] is a document of the user's.
     *
     * A range is a whole field – both times of a header, a whole textual date – and not just the
     * bytes in it that differ. Moving a date by a second changes one byte of a time, and an undo
     * that knew only that byte would put it back into whatever time another program has written
     * there since, leaving a date that neither of them set. With the whole field recorded, the undo
     * sees that the field is no longer what this write left and refuses.
     */
    fun writeCreationTime(
        target: RandomAccessTarget,
        epochMillis: Long,
        zone: ZoneId = ZoneId.systemDefault(),
        apply: PatchApplier = PatchApplier.Direct,
    ): List<BytePatch> {
        val fileSize = target.size()
        val atoms = Mp4Atoms.parseFile(target, 0L, fileSize)
        if (atoms.none { it.type == "ftyp" || it.type == "moov" || it.type == "mdat" }) {
            throw IOException("This does not look like an MP4/MOV file")
        }
        val moov = atoms.firstOrNull { it.type == "moov" }
            ?: throw IOException("No 'moov' atom – the video is incomplete or unsupported")
        if (moov.size > MAX_IN_MEMORY) throw IOException("The 'moov' atom is too large (${moov.size} B)")

        val buf = Mp4Atoms.readBytes(target, moov.offset, moov.size.toInt())
        val original = buf.copyOf()
        val patched = patchTimes(buf, epochMillis, zone)
        if (patched.mvhd == 0) throw IOException("No 'mvhd' header – nowhere to store the date")
        val patches = patched.fields
            .map { BytePatch(moov.offset + it.first, original.copyOfRange(it.first, it.last + 1), buf.copyOfRange(it.first, it.last + 1)) }
            .filterNot { it.changesNothing }
        apply.run(target, patches) {
            if (!Mp4Atoms.readBytes(target, moov.offset, moov.size.toInt()).contentEquals(buf)) {
                throw IOException("The video headers differ from the requested date after writing")
            }
        }
        return patches
    }

    /** What a file says about the zone of its date once [writeCreationTime] has gone through. */
    enum class NamedZone {
        /** The zone of the write. */
        WRITTEN,

        /**
         * Another one: its textual date is in UTC or in a form that could not be rewritten. The
         * moment itself is stored all the same.
         */
        OTHER,

        /** None at all: nothing in the file disagrees with the write, and nothing in it says the zone either. */
        NONE,
    }

    /**
     * Which zone the file, read again after [writeCreationTime], names for its date, set against
     * [zone] at [epochMillis]. A file that cannot be read again is taken to name none.
     * Never throws: this is asked after the write went through, and must not turn it into a failure.
     */
    fun namedZone(target: RandomAccessTarget, epochMillis: Long, zone: ZoneId): NamedZone = try {
        when (readDates(target)?.offset) {
            null -> NamedZone.NONE
            zone.rules.getOffset(Instant.ofEpochMilli(epochMillis)) -> NamedZone.WRITTEN
            else -> NamedZone.OTHER
        }
    } catch (e: Exception) {
        NamedZone.NONE
    }

    /**
     * [epochMillis] written the way [current], a textual date of the file, is written, and exactly
     * as long: the offset with or without a colon, as many digits of a second's fraction. A date in
     * UTC (`…Z`) stays in UTC: there is no room for another offset. Null when [current] is in no
     * form this writer knows; such a text is not touched.
     */
    internal fun inFormOf(current: String, epochMillis: Long, zone: ZoneId): String? {
        val match = TEXT_DATE.matchEntire(current) ?: return null
        val (fraction, offset) = match.destructured
        val at = Instant.ofEpochMilli(epochMillis).atZone(if (offset == "Z") ZoneOffset.UTC else zone)
        return buildString {
            append(TEXT_DATE_LOCAL.format(at))
            if (fraction.isNotEmpty()) append('.').append(String.format(Locale.ROOT, "%09d", at.nano).take(fraction.length - 1))
            append(
                when {
                    offset == "Z" -> "Z"
                    ':' in offset -> TEXT_DATE_COLON_OFFSET.format(at)
                    else -> TEXT_DATE_COMPACT_OFFSET.format(at)
                },
            )
        }
    }

    /**
     * Takes a [writeCreationTime] back by restoring the old bytes of its [patches]. Refuses with
     * [FileChangedException], writing nothing, when the file no longer holds that write where it is
     * read from: the check [BytePatch.revert] makes on every field the write set (fields that are
     * already back as they were are the undo done), and that the patches still lie inside the
     * file's `moov` atom. A writer without room to grow the header where it is (the Geo part adding
     * a position) appends a new header and turns the old one into a `free` atom. The old bytes are
     * then still where the patches point, but restoring them would change nothing a player reads.
     * [stillAsLeft] is passed on to [BytePatch.revert], which says when it is asked.
     */
    fun revertCreationTime(
        target: RandomAccessTarget,
        patches: List<BytePatch>,
        apply: PatchApplier = PatchApplier.Direct,
        stillAsLeft: () -> Unit = {},
    ) {
        val moov = Mp4Atoms.parseFile(target, 0L, target.size()).firstOrNull { it.type == "moov" }
        if (moov == null || patches.any { it.offset < moov.offset || it.offset + it.new.size > moov.end }) {
            throw FileChangedException()
        }
        BytePatch.revert(target, patches, apply, stillAsLeft)
    }

    /**
     * How many headers [patchTimes] updated (`mvhd` is the one Android reads the date from), and
     * [fields], where in the `moov` buffer each field it set lies.
     */
    internal class Patched(val mvhd: Int, val trackHeaders: Int, val textDates: Int, val utcOffsets: Int, val fields: List<IntRange>)

    /** Patches every `mvhd`, `tkhd` and `mdhd` header (and the textual dates, each in its own form) in a `moov` buffer, in place. */
    internal fun patchTimes(moov: ByteArray, epochMillis: Long, zone: ZoneId = ZoneId.systemDefault()): Patched {
        val moovAtom = Mp4Atoms.moovAtom(moov)
        val seconds = toMp4Seconds(epochMillis)
        val fields = ArrayList<IntRange>()
        var mvhd = 0
        var tracks = 0
        for (child in Mp4Atoms.children(moov, moovAtom)) {
            when (child.type) {
                "mvhd" -> { fields += patchHeader(moov, child, seconds); mvhd++ }
                "trak" -> for (t in Mp4Atoms.childrenOrEmpty(moov, child)) {
                    when (t.type) {
                        "tkhd" -> { fields += patchHeader(moov, t, seconds); tracks++ }
                        "mdia" -> for (m in Mp4Atoms.childrenOrEmpty(moov, t)) {
                            if (m.type == "mdhd") { fields += patchHeader(moov, m, seconds); tracks++ }
                        }
                    }
                }
            }
        }
        val textDates = patchTextDates(moov, moovAtom, epochMillis, zone)
        val utcOffsets = patchUtcOffsets(moov, moovAtom, epochMillis, zone)
        return Patched(mvhd, tracks, textDates.size, utcOffsets.size, fields + textDates + utcOffsets)
    }

    /** The `mvhd` creation time of a `moov` buffer as epoch millis, or null when absent/unset/implausible. */
    internal fun readCreationTime(moov: ByteArray): Long? {
        val moovAtom = Mp4Atoms.moovAtom(moov)
        val mvhd = Mp4Atoms.children(moov, moovAtom).firstOrNull { it.type == "mvhd" } ?: return null
        val bb = ByteBuffer.wrap(moov)
        val body = mvhd.bodyOffset.toInt()
        val seconds = when (moov[body].toInt() and 0xFF) {
            0 -> if (mvhd.bodySize >= 12) bb.getInt(body + 4).toLong() and 0xFFFFFFFFL else return null
            1 -> if (mvhd.bodySize >= 20) bb.getLong(body + 4) else return null
            else -> return null
        }
        if (seconds == 0L) return null
        val millis = fromMp4Seconds(seconds)
        return if (millis < MIN_PLAUSIBLE_MILLIS) null else millis
    }

    /** The first textual creation date (`com.apple.quicktime.creationdate`, else iTunes `©day`), or null. */
    internal fun readTextDate(moov: ByteArray): String? {
        val data = textDateAtoms(moov, Mp4Atoms.moovAtom(moov)).firstOrNull() ?: return null
        return String(moov, data.bodyOffset.toInt() + 8, (data.bodySize - 8).toInt(), Charsets.UTF_8)
    }

    /** The raw `samsung.android.utc_offset` value (trailing NULs removed), or null when the file has none. */
    internal fun readUtcOffset(moov: ByteArray): String? {
        val data = utcOffsetAtoms(moov, Mp4Atoms.moovAtom(moov)).firstOrNull() ?: return null
        return Mp4Atoms.textPayload(moov, data)?.trimEnd('\u0000')?.trim()?.takeIf { it.isNotEmpty() }
    }

    /**
     * Rewrites every `samsung.android.utc_offset` value with the offset of [zone] at the new time, in
     * the form the file already uses (`+0100` or `+01:00`); values in any other form are left alone.
     * Returns where the rewritten values lie.
     */
    private fun patchUtcOffsets(buf: ByteArray, moovAtom: Atom, epochMillis: Long, zone: ZoneId): List<IntRange> {
        val patched = ArrayList<IntRange>()
        for (data in utcOffsetAtoms(buf, moovAtom)) {
            val current = Mp4Atoms.textPayload(buf, data)?.trimEnd('\u0000') ?: continue
            val formatted = when {
                COMPACT_OFFSET.matches(current) -> Parsers.formatCompactOffset(epochMillis, zone)
                COLON_OFFSET.matches(current) -> Parsers.formatExifOffset(epochMillis, zone)
                else -> continue
            }.toByteArray(Charsets.UTF_8)
            if (formatted.size != current.length) continue
            val start = data.bodyOffset.toInt() + 8
            System.arraycopy(formatted, 0, buf, start, formatted.size)
            patched += start until start + formatted.size
        }
        return patched
    }

    /** UTF-8 `data` atoms of the `samsung.android.utc_offset` key under `moov/meta` (or `moov/udta/meta`). */
    private fun utcOffsetAtoms(buf: ByteArray, moovAtom: Atom): List<Atom> {
        val result = ArrayList<Atom>()
        for (child in Mp4Atoms.children(buf, moovAtom)) {
            when (child.type) {
                "meta" -> result += keyedDataAtoms(buf, child, SAMSUNG_UTC_OFFSET_KEY)
                "udta" -> for (u in Mp4Atoms.childrenOrEmpty(buf, child)) {
                    if (u.type == "meta") result += keyedDataAtoms(buf, u, SAMSUNG_UTC_OFFSET_KEY)
                }
            }
        }
        return result
    }

    /** UTF-8 `data` atoms of the keys-style entry [key] inside one `meta` atom. */
    private fun keyedDataAtoms(buf: ByteArray, meta: Atom, key: String): List<Atom> {
        val children = Mp4Atoms.metaChildren(buf, meta)
        val ilst = children.firstOrNull { it.type == "ilst" } ?: return emptyList()
        val keys = children.firstOrNull { it.type == "keys" } ?: return emptyList()
        val index = Mp4Atoms.keyNames(buf, keys).indexOf(key)
        if (index < 0) return emptyList()
        val type = Mp4Atoms.typeFromInt(index + 1)
        return Mp4Atoms.childrenOrEmpty(buf, ilst)
            .filter { it.type == type }
            .flatMap { entry -> Mp4Atoms.childrenOrEmpty(buf, entry).filter { Mp4Atoms.textPayload(buf, it) != null } }
    }

    /** Sets the creation and the modification time of a header; returns where the two lie. */
    private fun patchHeader(buf: ByteArray, atom: Atom, seconds: Long): IntRange {
        val bb = ByteBuffer.wrap(buf)
        val body = atom.bodyOffset.toInt()
        return when (val version = buf[body].toInt() and 0xFF) {
            0 -> {
                if (atom.bodySize < 12) throw IOException("Damaged atom '${atom.type}'")
                if (seconds !in 0L..0xFFFFFFFFL) throw IOException("Date outside the range of a 32-bit MP4 header ('${atom.type}')")
                bb.putInt(body + 4, seconds.toInt())
                bb.putInt(body + 8, seconds.toInt())
                body + 4 until body + 12
            }
            1 -> {
                if (atom.bodySize < 20) throw IOException("Damaged atom '${atom.type}'")
                bb.putLong(body + 4, seconds)
                bb.putLong(body + 12, seconds)
                body + 4 until body + 20
            }
            else -> throw IOException("Unknown version of atom '${atom.type}' ($version)")
        }
    }

    // ---- textual dates (QuickTime keys / iTunes ilst) ----------------------------------------

    /** Rewrites the textual dates, each in its own form; returns where the rewritten ones lie. */
    private fun patchTextDates(buf: ByteArray, moovAtom: Atom, epochMillis: Long, zone: ZoneId): List<IntRange> {
        val patched = ArrayList<IntRange>()
        for (data in textDateAtoms(buf, moovAtom)) {
            val start = data.bodyOffset.toInt() + 8
            val length = (data.bodySize - 8).toInt()
            val formatted = inFormOf(String(buf, start, length, Charsets.UTF_8), epochMillis, zone)?.toByteArray(Charsets.UTF_8) ?: continue
            if (formatted.size != length) continue // the file layout must not change
            System.arraycopy(formatted, 0, buf, start, length)
            patched += start until start + length
        }
        return patched
    }

    /**
     * UTF-8 `data` atoms holding the creation date: under `moov/meta` (QuickTime keys style,
     * `com.apple.quicktime.creationdate`) first, then `moov/udta/meta` (iTunes `©day`).
     */
    private fun textDateAtoms(buf: ByteArray, moovAtom: Atom): List<Atom> {
        val result = ArrayList<Atom>()
        for (child in Mp4Atoms.children(buf, moovAtom)) {
            when (child.type) {
                "meta" -> result += textDateAtomsInMeta(buf, child)
                "udta" -> for (u in Mp4Atoms.childrenOrEmpty(buf, child)) {
                    if (u.type == "meta") result += textDateAtomsInMeta(buf, u)
                }
            }
        }
        return result
    }

    private fun textDateAtomsInMeta(buf: ByteArray, meta: Atom): List<Atom> {
        val children = Mp4Atoms.metaChildren(buf, meta)
        val ilst = children.firstOrNull { it.type == "ilst" } ?: return emptyList()
        val wanted = HashSet<String>()
        wanted += ITUNES_DAY
        children.firstOrNull { it.type == "keys" }
            ?.let { Mp4Atoms.keyNames(buf, it).indexOf(APPLE_CREATION_DATE_KEY) }
            ?.takeIf { it >= 0 }
            ?.let { wanted += Mp4Atoms.typeFromInt(it + 1) }
        val result = ArrayList<Atom>()
        for (entry in Mp4Atoms.childrenOrEmpty(buf, ilst)) {
            if (entry.type !in wanted) continue
            for (data in Mp4Atoms.childrenOrEmpty(buf, entry)) {
                if (Mp4Atoms.textPayload(buf, data) != null) result += data // UTF-8 text only
            }
        }
        return result
    }
}
