package pl.przeor.photocleaner.timeline.meta

import pl.przeor.photocleaner.files.MediaTypes
import pl.przeor.photocleaner.files.SafeWriter
import pl.przeor.photocleaner.timeline.meta.ExifInPlaceWriter.Container
import pl.przeor.photocleaner.timeline.meta.ExifInPlaceWriter.Status
import pl.przeor.photocleaner.timeline.model.MediaItem
import java.io.File
import java.io.IOException
import java.time.ZoneId

/**
 * Decides how (and whether) the capture date of a file can be written, and does it.
 *
 * Wherever the file already has the fields, they are overwritten where they are, and nothing else
 * changes: MP4 headers, and the EXIF date fields of JPEG and HEIC/AVIF photos. Only a photo that
 * lacks them (no date, or no time-zone field for a zone that has to be stored) is written anew by
 * [ExifDateWriter]. All of it is done to a copy, which [SafeWriter] puts in the place of the file.
 */
object DateWriter {
    private const val JPEG = "image/jpeg"

    enum class Support {
        /** JPEG, PNG, WebP: EXIF, in place when possible, otherwise by rewriting the file. */
        EXIF,
        /** HEIC, AVIF: EXIF date fields can be overwritten in place but not added. */
        HEIF,
        /** MP4, MOV, 3GP: header times patched in place. */
        MP4,
        NONE,
    }

    /** Whether the zone of a write is in the file. */
    private class Zone(
        /**
         * False when the zone was not written: a photo has no time-zone field, so only the local
         * time went in; a video names its zone in a field that cannot take the new one.
         */
        val stored: Boolean,
        /**
         * True when the file itself now names the zone of the write. A video that names no zone
         * still names none after it: nothing was left unsaved ([stored]), yet the zone is
         * nowhere in the file, and must not be shown as if it had been read from it.
         */
        val inFile: Boolean = stored,
    )

    /** A finished write: what takes it back, and what became of its zone (see [Zone]). */
    class Outcome(val written: SafeWriter.Written, val zoneStored: Boolean, val zoneInFile: Boolean)

    /**
     * Thrown before anything is written: what the file says about its date is not what the list
     * shows for it, so nobody has seen what a write would replace.
     */
    class UnseenDateException(message: String) : IOException(message)

    /**
     * Why nothing is written to [item], given what its file says now that it was read again
     * ([fresh]); null when the write may go ahead. It may only when the file reads and holds what
     * the list shows for it – the same date in the same zone, or no date: one that is there and
     * is not the one shown would be replaced without anybody having seen it.
     *
     * The list can be behind the file: another app may have written to the file since it was read,
     * and a file the scan could not read is shown like one without a date ([MediaItem.dateUnknown]).
     */
    internal fun refusal(item: MediaItem, fresh: MetadataReader.FileMetadata): IOException? {
        val name = item.name
        val found = fresh.captureDate
        return when {
            item.dateUnknown -> when {
                !fresh.wasRead -> IOException("$name could not be read when the folder was scanned and cannot be read now, so nothing was written to it")
                found != null -> UnseenDateException(
                    "$name already has a date, which could not be read when the folder was scanned, so nothing was written to it",
                )
                else -> null
            }
            !fresh.wasRead -> IOException("$name cannot be read right now, so nothing was written to it")
            found?.epochMillis == item.takenAt && found?.offset == item.zoneOffset -> null
            found == null -> UnseenDateException("$name no longer has the date the list shows, so nothing was written to it")
            item.takenAt == null -> UnseenDateException("$name has a date that the list does not show yet, so nothing was written to it")
            else -> UnseenDateException("$name has another date or time zone than the list shows, so nothing was written to it")
        }
    }

    fun support(item: MediaItem): Support = when {
        !item.isVideo && item.mime in ExifDateWriter.WRITABLE_MIME_TYPES -> Support.EXIF
        !item.isVideo && MediaTypes.isHeif(item.mime) -> Support.HEIF
        item.isVideo && MediaTypes.isIsoBmff(item.mime) -> Support.MP4
        else -> Support.NONE
    }

    /**
     * Writes [epochMillis] into the file's metadata; [zone] is what the local-time fields and
     * offsets are expressed in. The file's modification time becomes the same instant, because
     * Samsung Gallery dates videos by it.
     *
     * Throws [UnseenDateException], and writes nothing, when the file does not hold the date
     * [item] shows (see [refusal]).
     */
    fun write(writer: SafeWriter, item: MediaItem, epochMillis: Long, zone: ZoneId): Outcome {
        if (!Parsers.isReadableDate(epochMillis, zone)) {
            throw IOException("A date before ${Parsers.MIN_PLAUSIBLE_YEAR} cannot be stored: the app would read it back as no date at all")
        }
        val support = support(item)
        if (support == Support.NONE) throw IOException("Format ${item.mime} does not support writing a date")
        refusal(item, MetadataReader.readMetadata(item.file, item.mime, item.isVideo))?.let { throw it }
        lateinit var outcome: Zone
        val written = writer.write(item.file, modified = epochMillis) { copy ->
            outcome = when (support) {
                Support.EXIF -> writeExif(copy, item.mime, epochMillis, zone)
                Support.HEIF -> writeHeif(copy, epochMillis, zone)
                else -> writeMp4(copy, epochMillis, zone)
            }
        }
        return Outcome(written, outcome.stored, outcome.inFile)
    }

    /** JPEG: in place when that gives exactly the requested date and zone; otherwise (and for PNG / WebP) a full rewrite. */
    private fun writeExif(copy: File, mime: String, epochMillis: Long, zone: ZoneId): Zone {
        if (mime == JPEG) {
            val result = fileTarget(copy, write = true).use {
                ExifInPlaceWriter.write(it, Container.JPEG, epochMillis, zone, ZoneId.systemDefault(), requireExact = true)
            }
            // Exact without a zone field: the requested zone is the device's, which readers assume
            // for such a photo. The date is right and the file still names no zone – that is said.
            if (result.status == Status.WRITTEN) return Zone(result.zoneStored)
        }
        // The rewrite adds the fields the photo lacks, the one for the zone among them.
        ExifDateWriter.write(copy, epochMillis, zone)
        return Zone(stored = true)
    }

    /** HEIC / AVIF: in place only; the zone is stored when the file has a field for it. */
    private fun writeHeif(copy: File, epochMillis: Long, zone: ZoneId): Zone {
        val result = fileTarget(copy, write = true).use {
            ExifInPlaceWriter.write(it, Container.HEIF, epochMillis, zone, ZoneId.systemDefault(), requireExact = false)
        }
        if (!result.written) {
            throw IOException("this photo has no capture-date field to overwrite, and adding one to HEIC or AVIF files is not supported")
        }
        return Zone(result.zoneStored)
    }

    /**
     * The moment is always stored. The zone is not when the file names one in a field that cannot
     * take the new one (a textual date in UTC, or in a form the writer does not know). A file
     * that names no zone is given none: nothing is at odds, and it still names none.
     */
    private fun writeMp4(copy: File, epochMillis: Long, zone: ZoneId): Zone = fileTarget(copy, write = true).use {
        Mp4DateWriter.writeCreationTime(it, epochMillis, zone)
        val named = Mp4DateWriter.namedZone(it, epochMillis, zone)
        Zone(stored = named != Mp4DateWriter.NamedZone.OTHER, inFile = named == Mp4DateWriter.NamedZone.WRITTEN)
    }
}
