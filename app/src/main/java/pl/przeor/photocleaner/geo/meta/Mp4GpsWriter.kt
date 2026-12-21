package pl.przeor.photocleaner.geo.meta

import pl.przeor.photocleaner.geo.meta.Mp4Atoms.Atom
import pl.przeor.photocleaner.geo.model.GpsData
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.util.Locale

/**
 * Writes a GPS position into an MP4/MOV file the way Android cameras do: a `©xyz` atom holding an
 * ISO 6709 string inside `moov/udta`. Only the `moov` atom is rewritten; media data is neither
 * re-encoded nor moved, so every change is small enough to be saved beforehand and undone
 * (see [plan] and [FilePatch]).
 *
 * Layouts handled:
 *  * `moov` after `mdat` (Android MediaRecorder default): the tail of the file is rewritten in place.
 *  * `moov` before `mdat` followed by a `free` atom (ffmpeg "faststart"): the size change is absorbed by `free`.
 *  * `moov` before `mdat` otherwise: the new `moov` is placed behind the media data and the old one
 *    is turned into a `free` atom. The chunk offsets stay valid because the media data stays where
 *    it is; the file grows by the size of the old `moov` and is no longer "faststart". The old
 *    `moov` counts as rewritten from end to end, although only its type changes (see [plan]).
 *
 * Fragmented files (`moof`) are refused in the last case: their `moov` has to precede the fragments.
 */
object Mp4GpsWriter {
    private const val MAX_IN_MEMORY = 64L * 1024 * 1024
    const val XYZ = "©xyz"
    private const val LANGUAGE_ENGLISH: Short = 0x15C7
    private val FRAGMENT_ATOMS = setOf("moof", "mfra", "sidx")

    /** Same format Android's MPEG4Writer uses: `%+08.4f%+09.4f/`. */
    fun iso6709(latitude: Double, longitude: Double): String =
        String.format(Locale.US, "%+08.4f%+09.4f/", latitude, longitude)

    /**
     * The position a video holds once [gps] has been written to it: what [iso6709] keeps, which is
     * four decimal places (about ten metres) and no altitude. That, and not [gps], is what the file
     * says from then on. Throws when it would read `0, 0`, which the app takes for "no position".
     */
    fun stored(gps: GpsData): GpsData {
        val stored = Parsers.parseIso6709(iso6709(gps.latitude, gps.longitude))
            ?: throw IOException("This position cannot be stored in a video")
        if (stored.isZero) {
            throw IOException("A video stores a position to four decimal places, and this one would be stored as 0, 0, which means \"no position\"")
        }
        return stored
    }

    /** Writes the position straight away; the app goes through [plan] so that the write can be undone. */
    fun writeLocation(target: RandomAccessTarget, latitude: Double, longitude: Double) {
        plan(target, latitude, longitude).applyTo(target)
    }

    /** The change that puts the position into [target], worked out without writing anything. */
    fun plan(target: RandomAccessTarget, latitude: Double, longitude: Double): FilePatch {
        val fileSize = target.size()
        val atoms = Mp4Atoms.parseFile(target, 0L, fileSize)
        if (atoms.none { it.type == "ftyp" || it.type == "moov" || it.type == "mdat" }) {
            throw IOException("This does not look like an MP4/MOV file")
        }
        val moov = atoms.firstOrNull { it.type == "moov" }
            ?: throw IOException("No 'moov' atom – the video file is incomplete or unsupported")
        if (moov.size > MAX_IN_MEMORY) throw IOException("The 'moov' atom is too large (${moov.size} B)")

        val oldMoov = Mp4Atoms.readBytes(target, moov.offset, moov.size.toInt())
        val newMoov = rebuildMoov(oldMoov, iso6709(latitude, longitude))
        val delta = newMoov.size.toLong() - moov.size
        val moovEnd = moov.end

        if (delta == 0L) return FilePatch(listOf(FilePatch.Write(moov.offset, newMoov)), fileSize)

        val mediaAfterMoov = atoms.any { it.type == "mdat" && it.offset >= moovEnd }
        val tailLength = fileSize - moovEnd
        if (!mediaAfterMoov && tailLength <= MAX_IN_MEMORY) {
            // moov sits at the end (possibly followed by small atoms): rewrite the tail only.
            patchChunkOffsets(newMoov, moovEnd, delta)
            return FilePatch(
                listOfNotNull(
                    FilePatch.Write(moov.offset, newMoov),
                    tail(target, moovEnd, fileSize)?.let { FilePatch.Write(moov.offset + newMoov.size, it) },
                ),
                fileSize + delta,
            )
        }

        val next = atoms.firstOrNull { it.offset == moovEnd }
        if (next != null && (next.type == "free" || next.type == "skip")) {
            val newFreeSize = next.size - delta
            if (newFreeSize == 0L || newFreeSize >= 8L) {
                return FilePatch(
                    listOfNotNull(
                        FilePatch.Write(moov.offset, newMoov),
                        if (newFreeSize > 0L) FilePatch.Write(moov.offset + newMoov.size, Mp4Atoms.atomHeader(newFreeSize, "free")) else null,
                    ),
                    fileSize,
                )
            }
        }

        // moov precedes the media data and has no room to grow. Moving the media to make room would
        // rewrite most of the file in place, which cannot be taken back once interrupted. The new
        // moov goes behind the media instead and the old one becomes a `free` atom.
        if (atoms.any { it.type in FRAGMENT_ATOMS } || Mp4Atoms.children(oldMoov, Mp4Atoms.moovAtom(oldMoov)).any { it.type == "mvex" }) {
            throw IOException("Fragmented MP4 files are not supported")
        }
        // Whatever follows the last mdat (trailing atoms, a vendor trailer) stays at the very end,
        // unless it is too large to hold in memory – then the new moov is simply appended.
        val lastMedia = atoms.lastOrNull { it.type == "mdat" && it.offset >= moovEnd }
        val insertAt = lastMedia?.end?.takeIf { fileSize - it <= MAX_IN_MEMORY } ?: fileSize
        // An atom whose header gives its size as 0 runs to the end of the file, wherever that
        // comes to be: a moov added behind it would become a part of it, and no player finds it there.
        if (insertAt == fileSize && runsToTheEnd(target, atoms.last())) {
            throw IOException("The last part of this video is marked as running to the end of the file, so a position cannot be added to it")
        }
        patchChunkOffsets(newMoov, insertAt, newMoov.size.toLong())
        return FilePatch(
            listOfNotNull(
                FilePatch.Write(moov.offset, abandoned(oldMoov)),
                FilePatch.Write(insertAt, newMoov),
                tail(target, insertAt, fileSize)?.let { FilePatch.Write(insertAt + newMoov.size, it) },
            ),
            fileSize + newMoov.size,
        )
    }

    /**
     * [moov] as the `free` atom it is left behind as. Only the four bytes of its type differ, yet
     * the write is of all of it. An undo makes these bytes the header the video is played by
     * again, so they have to be what they were: what a write covers is what gets saved before it,
     * put back by the undo, and held against the file before the undo starts. With the type alone
     * in the write, whatever was done to the rest in between would come back as the header.
     */
    private fun abandoned(moov: ByteArray): ByteArray =
        moov.copyOf().also { "free".toByteArray(Mp4Atoms.LATIN1).copyInto(it, destinationOffset = 4) }

    /** True when the header of [atom] gives its size as 0, which stands for "to the end of the file". */
    private fun runsToTheEnd(target: RandomAccessTarget, atom: Atom): Boolean =
        atom.headerSize == 8 && ByteBuffer.wrap(Mp4Atoms.readBytes(target, atom.offset, 4)).int == 0

    /** The ISO 6709 string of the first `©xyz` atom in [target], or null when the file has none. */
    fun readLocation(target: RandomAccessTarget): String? = readLocations(target).firstOrNull()

    /**
     * The ISO 6709 strings of all `©xyz` atoms a write takes out of [target] (see [rebuildUdta]):
     * a file can hold more than one, and the first need not be the one that says where it was shot.
     */
    fun readLocations(target: RandomAccessTarget): List<String> {
        val moov = Mp4Atoms.parseFile(target, 0L, target.size()).firstOrNull { it.type == "moov" } ?: return emptyList()
        if (moov.size > MAX_IN_MEMORY) return emptyList()
        val bytes = Mp4Atoms.readBytes(target, moov.offset, moov.size.toInt())
        val udta = Mp4Atoms.children(bytes, Mp4Atoms.moovAtom(bytes)).firstOrNull { it.type == "udta" } ?: return emptyList()
        return Mp4Atoms.children(bytes, udta).filter { it.type == XYZ }.mapNotNull { xyz ->
            val body = xyz.bodyOffset.toInt()
            if (xyz.end - body < 4) return@mapNotNull null
            val length = ByteBuffer.wrap(bytes).getShort(body).toInt() and 0xFFFF
            if (body + 4 + length > xyz.end) return@mapNotNull null
            String(bytes, body + 4, length, Charsets.US_ASCII)
        }
    }

    /**
     * The position a video holds that a write would take out: the first of its `©xyz` atoms that
     * gives a real one. An atom that is empty, cannot be read or says `0, 0` gives none, and does
     * not hide a real one in an atom after it.
     */
    fun positionHeld(target: RandomAccessTarget): GpsData? =
        readLocations(target).firstNotNullOfOrNull { text -> Parsers.parseIso6709(text)?.takeUnless { it.isZero } }

    /** The bytes from [start] to the end of the file, or null when there are none. */
    private fun tail(target: RandomAccessTarget, start: Long, fileSize: Long): ByteArray? =
        if (fileSize > start) Mp4Atoms.readBytes(target, start, (fileSize - start).toInt()) else null

    // ---- moov rebuilding ----------------------------------------------------------------------

    internal fun rebuildMoov(moov: ByteArray, location: String): ByteArray {
        val moovAtom = Mp4Atoms.moovAtom(moov)
        val body = ByteArrayOutputStream(moov.size + 64)
        var udtaReplaced = false
        for (child in Mp4Atoms.children(moov, moovAtom)) {
            if (child.type == "udta" && !udtaReplaced) {
                udtaReplaced = true
                body.write(rebuildUdta(moov, child, location))
            } else {
                body.write(moov, child.offset.toInt(), child.size.toInt())
            }
        }
        if (!udtaReplaced) body.write(buildUdta(emptyList(), location))
        return Mp4Atoms.wrap("moov", body.toByteArray())
    }

    private fun rebuildUdta(moov: ByteArray, udta: Atom, location: String): ByteArray {
        val kept = Mp4Atoms.children(moov, udta)
            .filter { it.type != XYZ }
            .map { moov.copyOfRange(it.offset.toInt(), it.end.toInt()) }
        return buildUdta(kept, location)
    }

    private fun buildUdta(kept: List<ByteArray>, location: String): ByteArray {
        val body = ByteArrayOutputStream()
        kept.forEach { body.write(it) }
        body.write(buildXyz(location))
        return Mp4Atoms.wrap("udta", body.toByteArray())
    }

    internal fun buildXyz(location: String): ByteArray {
        val text = location.toByteArray(Charsets.US_ASCII)
        val body = ByteBuffer.allocate(4 + text.size)
            .putShort(text.size.toShort())
            .putShort(LANGUAGE_ENGLISH)
            .put(text)
        return Mp4Atoms.wrap(XYZ, body.array())
    }

    /** Adds [delta] to every `stco`/`co64` entry that points at or beyond [threshold] (an absolute file offset). */
    internal fun patchChunkOffsets(moov: ByteArray, threshold: Long, delta: Long) {
        val bb = ByteBuffer.wrap(moov)
        val moovAtom = Mp4Atoms.moovAtom(moov)
        for (trak in Mp4Atoms.children(moov, moovAtom).filter { it.type == "trak" }) {
            for (mdia in Mp4Atoms.children(moov, trak).filter { it.type == "mdia" }) {
                for (minf in Mp4Atoms.children(moov, mdia).filter { it.type == "minf" }) {
                    for (stbl in Mp4Atoms.children(moov, minf).filter { it.type == "stbl" }) {
                        for (table in Mp4Atoms.children(moov, stbl)) {
                            val entrySize = when (table.type) {
                                "stco" -> 4
                                "co64" -> 8
                                else -> continue
                            }
                            val base = table.bodyOffset.toInt() // version(1) + flags(3), then entry_count
                            val count = bb.getInt(base + 4)
                            if (count < 0 || base + 8 + count.toLong() * entrySize > table.end) {
                                throw IOException("Corrupted ${table.type} table")
                            }
                            for (i in 0 until count) {
                                val p = base + 8 + i * entrySize
                                if (entrySize == 4) {
                                    val value = bb.getInt(p).toLong() and 0xFFFFFFFFL
                                    if (value >= threshold) {
                                        val updated = value + delta
                                        if (updated > 0xFFFFFFFFL) throw IOException("The data offset exceeds 4 GB (stco)")
                                        bb.putInt(p, updated.toInt())
                                    }
                                } else {
                                    val value = bb.getLong(p)
                                    if (value >= threshold) bb.putLong(p, value + delta)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
