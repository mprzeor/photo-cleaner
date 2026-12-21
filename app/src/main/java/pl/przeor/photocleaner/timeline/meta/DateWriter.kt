package pl.przeor.photocleaner.timeline.meta

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Log
import pl.przeor.photocleaner.di.MediaWrites
import pl.przeor.photocleaner.timeline.PendingWrites
import pl.przeor.photocleaner.timeline.io.ContentDigest
import pl.przeor.photocleaner.timeline.io.FileTimes
import pl.przeor.photocleaner.timeline.io.SafOps
import pl.przeor.photocleaner.timeline.io.SafeReplace
import pl.przeor.photocleaner.timeline.meta.ExifInPlaceWriter.Container
import pl.przeor.photocleaner.timeline.meta.ExifInPlaceWriter.Status
import pl.przeor.photocleaner.timeline.model.MediaItem
import pl.przeor.photocleaner.timeline.scan.MediaTypes
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneId

/**
 * Decides how (and whether) the capture date of a file can be written, and does it.
 *
 * Wherever the file already has the fields, they are overwritten in place: MP4 headers, and the
 * EXIF date fields of JPEG and HEIC/AVIF photos. Only a photo that lacks them (no date, or no
 * time-zone field for a zone that has to be stored) is rewritten as a whole, and that goes through
 * [SafeReplace] so an interrupted write is completed later instead of costing the file.
 *
 * Every write reports an [Undo] that puts the file back byte for byte with [revert].
 */
object DateWriter {
    private const val TAG = "DateWriter"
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

    /** What it takes to put a file back exactly as it was before a write. */
    sealed interface Undo {
        /**
         * The write changed these byte ranges in place. [left] is the date and zone the file
         * gave once the write was in it, read like any other file's; null when it could not be
         * read then. [patches] hold only the fields the write changed – one that was right
         * already is not among them – so they recognise the file by those alone: after a
         * correction of nothing but the zone, by its offset fields. [left] is all of what the
         * write left, and the undo goes ahead only while the file still says that
         * (see [undoRefusal]).
         */
        class Patches(val patches: List<BytePatch>, val left: DateLeft? = null) : Undo

        /**
         * The write replaced the whole file; [file] is a private copy of the original, [original]
         * the [ContentDigest] it had when it was made, and [written] that of what the write left
         * in the document.
         */
        class Original(val file: File, val written: ByteArray, val original: ByteArray) : Undo {
            /**
             * Throws [DamagedUndoException] unless [file] is still the copy that was put away. It
             * has been lying in the app's storage since the write; put back cut short or changed,
             * it would be written over the good file and read back as an undo that worked.
             */
            fun requireIntact() {
                val intact = try {
                    file.isFile && ContentDigest.of(file).contentEquals(original)
                } catch (e: IOException) {
                    throw IOException("The copy of the original kept for the undo cannot be read right now (${e.message ?: e.javaClass.simpleName})", e)
                }
                if (!intact) throw DamagedUndoException()
            }
        }

        /**
         * False when this undo can never go through any more, so that keeping it would be offering
         * something that cannot be had: the file has been changed since ([FileChangedException]),
         * the copy of the original is damaged ([DamagedUndoException]), or the copy is no longer
         * there – it was handed to the journal, which completes the undo by itself. Any other
         * [failure] – the storage is out, an earlier unfinished write is in the way – happened
         * before anything was written, and the undo can be tried again.
         */
        fun stillPossibleAfter(failure: Throwable): Boolean = when {
            failure is FileChangedException || failure is DamagedUndoException -> false
            this is Original -> file.isFile
            else -> true
        }
    }

    /**
     * The date and zone a file gave once a write was in it ([date]), and the zone the device was
     * set to when that was read ([device]).
     */
    class DateLeft(val date: MetadataReader.CaptureDate, val device: ZoneId) {
        /**
         * True when [now], read on a device set to [deviceNow], is what the file gave then.
         *
         * A photo without a zone field holds a local time and nothing else; the moment it stands
         * for is worked out with the zone of the device. Once the device is set to another zone
         * the same photo gives another moment, and that is not a photo that was changed: it is
         * known by its local time. A video without a zone holds a moment, which is the same
         * wherever the device is.
         */
        internal fun isGivenBy(now: MetadataReader.CaptureDate?, deviceNow: ZoneId, isVideo: Boolean): Boolean = when {
            now == null -> false
            isVideo || date.offset != null || now.offset != null -> now == date
            else -> localTime(date.epochMillis, device) == localTime(now.epochMillis, deviceNow)
        }

        private fun localTime(epochMillis: Long, zone: ZoneId) = Instant.ofEpochMilli(epochMillis).atZone(zone).toLocalDateTime()
    }

    /** How the write went beyond "it worked". */
    class Outcome(
        /** Whether the file's modification time followed the new date. */
        val fileTime: FileTimes.Result,
        /**
         * False when the zone was not written: a photo has no time-zone field, so only the local
         * time went in; a video names its zone in a field that cannot take the new one.
         */
        val zoneStored: Boolean,
        /**
         * True when the file itself now names the zone of the write. A video that names no zone
         * still names none after it: nothing was left unsaved ([zoneStored]), yet the zone is
         * nowhere in the file, and must not be shown as if it had been read from it.
         */
        val zoneInFile: Boolean,
        val undo: Undo,
        /**
         * The modification time the file had right before the write – what [revert] puts back.
         * Read from the file then, because the list can be behind it: something may have been
         * written to the file since the scan. What the list has, when the app cannot read the
         * time itself.
         */
        val modifiedBefore: Long,
    )

    private class Done(val undo: Undo, val zoneStored: Boolean, val zoneInFile: Boolean = zoneStored) {
        constructor(undo: Undo, named: Mp4DateWriter.NamedZone) :
            this(undo, zoneStored = named != Mp4DateWriter.NamedZone.OTHER, zoneInFile = named == Mp4DateWriter.NamedZone.WRITTEN)
    }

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
     * The list can be behind the file. After a start it is what an earlier run remembered, until
     * the scan has got to the file; another app may have written to the file since it was read;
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

    /**
     * Why a write that left [left] in [item]'s file is not taken back, given what the file says
     * now that it was read again ([fresh], on a device set to [device]); null when it may be. It
     * may only while the file still gives the date and zone the write left. Another date means
     * that the file was written to since, or is another file under the same name, and putting
     * old fields back into it would leave a date that nobody has set: the fields of this write
     * beside those of someone else's.
     *
     * A file that cannot be read right now is not thereby changed: that undo can be tried again.
     */
    internal fun undoRefusal(item: MediaItem, left: DateLeft, fresh: MetadataReader.FileMetadata, device: ZoneId): IOException? = when {
        !fresh.wasRead -> IOException("${item.name} cannot be read right now, so its date was left as it is")
        left.isGivenBy(fresh.captureDate, device, item.isVideo) -> null
        else -> FileChangedException()
    }

    fun support(item: MediaItem): Support = when {
        !item.isVideo && item.mime in ExifDateWriter.WRITABLE_MIME_TYPES -> Support.EXIF
        !item.isVideo && MediaTypes.isHeif(item.name, item.mime) -> Support.HEIF
        item.isVideo && MediaTypes.isIsoBmff(item.name, item.mime) -> Support.MP4
        else -> Support.NONE
    }

    /**
     * Writes [epochMillis] into the file's metadata; [zone] is what the local-time fields and
     * offsets are expressed in. Then sets the file's modification time to the same instant (when
     * the app may), because Samsung Gallery dates videos by it.
     *
     * [backup] is where a copy of the original goes when the file has to be replaced as a whole
     * (it is not created for in-place writes); the caller owns it afterwards.
     *
     * Throws [UnseenDateException], and writes nothing, when the file does not hold the date
     * [item] shows (see [refusal]).
     */
    fun write(context: Context, item: MediaItem, epochMillis: Long, zone: ZoneId, backup: File): Outcome = MediaWrites.exclusive {
        if (!Parsers.isReadableDate(epochMillis, zone)) {
            throw IOException("A date before ${Parsers.MIN_PLAUSIBLE_YEAR} cannot be stored: the app would read it back as no date at all")
        }
        // What an earlier write left unfinished on this document comes first: until it is settled
        // the document may be incomplete, and the next start would settle it over this write.
        PendingWrites.finish(context, item.uri)
        // The list may be behind the file (see [refusal]). What the file says now is what this
        // write replaces, so it is read again – here, where no other write of the app comes in
        // between.
        val fresh = MetadataReader.readMetadata(context, item.uri, item.name, item.mime, item.isVideo)
        refusal(item, fresh)?.let { throw it }
        // Likewise the modification time: the one an undo puts back is the one the file has now.
        val modifiedBefore = FileTimes.modified(context, item.uri) ?: item.lastModified
        val done = when (support(item)) {
            Support.EXIF -> writeExif(context, item, epochMillis, zone, backup)
            Support.HEIF -> writeHeif(context, item, epochMillis, zone, backup)
            Support.MP4 -> writeMp4(context, item, epochMillis, zone, backup)
            Support.NONE -> throw IOException("Format ${item.mime} does not support writing a date")
        }
        val undo = when (val made = done.undo) {
            is Undo.Patches -> Undo.Patches(made.patches, dateLeftIn(context, item))
            is Undo.Original -> made
        }
        Outcome(FileTimes.apply(context, item.uri, item.mime, epochMillis), done.zoneStored, done.zoneInFile, undo, modifiedBefore)
    }

    /**
     * What [item]'s file gives as its date right after a write. Null when it cannot be read now:
     * the date is in the file, and a read that fails must not turn that into a failed write. The
     * undo then goes by the changed fields alone.
     */
    private fun dateLeftIn(context: Context, item: MediaItem): DateLeft? {
        val device = ZoneId.systemDefault()
        return MetadataReader.readMetadata(context, item.uri, item.name, item.mime, item.isVideo).captureDate?.let { DateLeft(it, device) }
    }

    /**
     * Takes back the write that produced [undo]: restores the bytes it changed (or the whole original
     * file) and then the modification time the file had before ([previousLastModified], which is
     * [Outcome.modifiedBefore]), when it is known and the app may set it; the result says whether
     * it could. Throws [FileChangedException] when the file no longer holds what that write left
     * in it: the fields it changed, and the date and zone the file gave with them
     * ([Undo.Patches.left]). Fields that are back as they were already – an earlier undo got as
     * far as its last byte – are left as they are, and the undo is done.
     */
    fun revert(context: Context, item: MediaItem, undo: Undo, previousLastModified: Long): FileTimes.Result = MediaWrites.exclusive {
        PendingWrites.finish(context, item.uri) // as in [write]
        when (undo) {
            is Undo.Patches -> {
                // Read before the file is opened for writing, and asked about only once the
                // fields are found as the write left them (see [BytePatch.revert]).
                val left = undo.left
                val device = ZoneId.systemDefault()
                val fresh = if (left != null) MetadataReader.readMetadata(context, item.uri, item.name, item.mime, item.isVideo) else null
                val stillAsLeft: () -> Unit = {
                    if (left != null && fresh != null) undoRefusal(item, left, fresh, device)?.let { refusal -> throw refusal }
                }
                val descriptor = openReadWrite(context, item.uri) ?: throw IOException("Cannot open the file for writing")
                descriptor.asRandomAccessTarget().use {
                    val apply = SafePatch.applier(context, item.uri, item.name)
                    if (support(item) == Support.MP4) {
                        Mp4DateWriter.revertCreationTime(it, undo.patches, apply, stillAsLeft)
                    } else {
                        BytePatch.revert(it, undo.patches, apply, stillAsLeft)
                    }
                }
            }
            is Undo.Original -> {
                // Putting the old file back would discard anything done to the document since.
                val current = SafOps.digest(context.contentResolver, item.uri)
                if (!current.contentEquals(undo.written)) throw FileChangedException()
                undo.requireIntact()
                SafeReplace.commit(context, item.uri, item.name, undo.file, replaces = current)
            }
        }
        if (previousLastModified <= 0L) FileTimes.Result.UNSUPPORTED_LOCATION else FileTimes.apply(context, item.uri, item.mime, previousLastModified)
    }

    /** JPEG: in place when that gives exactly the requested date and zone; otherwise (and for PNG / WebP) a full rewrite. */
    private fun writeExif(context: Context, item: MediaItem, epochMillis: Long, zone: ZoneId, backup: File): Done {
        if (item.mime == JPEG) {
            val result = openReadWrite(context, item.uri)?.asRandomAccessTarget()?.use {
                ExifInPlaceWriter.write(
                    it, Container.JPEG, epochMillis, zone, ZoneId.systemDefault(), requireExact = true,
                    apply = SafePatch.applier(context, item.uri, item.name),
                )
            }
            Log.d(TAG, "In-place EXIF write for ${item.name}: ${result?.status}")
            // Exact without a zone field: the requested zone is the device's, which readers assume
            // for such a photo. The date is right and the file still names no zone – that is said.
            if (result != null && result.status == Status.WRITTEN) return Done(Undo.Patches(result.patches), result.zoneStored)
        }
        // The rewrite adds the fields the photo lacks, the one for the zone among them.
        return Done(ExifDateWriter.write(context, item.uri, item.name, epochMillis, zone, backup), zoneStored = true)
    }

    /** HEIC / AVIF: in place only; the zone is stored when the file has a field for it. */
    private fun writeHeif(context: Context, item: MediaItem, epochMillis: Long, zone: ZoneId, backup: File): Done {
        val device = ZoneId.systemDefault()
        val patch = { target: RandomAccessTarget, apply: PatchApplier ->
            ExifInPlaceWriter.write(target, Container.HEIF, epochMillis, zone, device, requireExact = false, apply = apply)
        }
        val descriptor = openReadWrite(context, item.uri)
        val result: ExifInPlaceWriter.Result?
        val undo: Undo
        if (descriptor != null) {
            result = descriptor.asRandomAccessTarget().use { patch(it, SafePatch.applier(context, item.uri, item.name)) }
            undo = Undo.Patches(result.patches)
        } else {
            val copied = viaPrivateCopy(context, item, backup) { copy -> patch(copy, PatchApplier.Direct).takeIf { it.written } }
            result = copied?.result
            undo = Undo.Original(backup, copied?.written ?: ByteArray(0), copied?.original ?: ByteArray(0))
        }
        if (result == null || !result.written) {
            throw IOException("this photo has no capture-date field to overwrite, and adding one to HEIC or AVIF files is not supported")
        }
        return Done(undo, result.zoneStored)
    }

    private fun writeMp4(context: Context, item: MediaItem, epochMillis: Long, zone: ZoneId, backup: File): Done {
        val descriptor = openReadWrite(context, item.uri)
        // The moment is always stored. The zone is not when the file names one in a field that
        // cannot take the new one (a textual date in UTC, or in a form the writer does not know).
        // A file that names no zone is given none: nothing is at odds, and it still names none.
        if (descriptor != null) {
            return descriptor.asRandomAccessTarget().use {
                val patches = Mp4DateWriter.writeCreationTime(it, epochMillis, zone, SafePatch.applier(context, item.uri, item.name))
                Done(Undo.Patches(patches), Mp4DateWriter.namedZone(it, epochMillis, zone))
            }
        }
        val copied = viaPrivateCopy(context, item, backup) { copy ->
            Mp4DateWriter.writeCreationTime(copy, epochMillis, zone)
            Mp4DateWriter.namedZone(copy, epochMillis, zone)
        } ?: throw IOException("The date could not be written")
        return Done(Undo.Original(backup, copied.written, copied.original), copied.result)
    }

    /** A read/write descriptor for patching in place, or null when the provider offers no random-access write. */
    private fun openReadWrite(context: Context, uri: Uri): ParcelFileDescriptor? = try {
        context.contentResolver.openFileDescriptor(uri, "rw")
    } catch (e: Exception) {
        Log.d(TAG, "No random-access write for $uri: $e")
        null
    }

    /** What [patch] returned, the [ContentDigest] of the content the document was replaced with, and that of the content it held before. */
    private class Copied<T>(val result: T, val written: ByteArray, val original: ByteArray)

    /**
     * For providers without random-access write: patches a private copy with [patch] and, unless it
     * returns null (nothing was changed), replaces the document with the copy through [SafeReplace].
     * The untouched original is copied to [backup] first.
     */
    private fun <T : Any> viaPrivateCopy(context: Context, item: MediaItem, backup: File, patch: (RandomAccessTarget) -> T?): Copied<T>? {
        val work = SafeReplace.newWorkFile(context)
        try {
            SafOps.copyToFile(context.contentResolver, item.uri, work)
            work.copyTo(backup, overwrite = true)
            val result = fileTarget(work).use(patch) ?: return null
            val written = ContentDigest.of(work)
            val original = ContentDigest.of(backup)
            SafeReplace.commit(context, item.uri, item.name, work, replaces = original)
            return Copied(result, written, original)
        } finally {
            work.delete() // already consumed when the commit went through
        }
    }
}
