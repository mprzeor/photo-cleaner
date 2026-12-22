package pl.przeor.photocleaner.geo

import android.content.Context
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import pl.przeor.photocleaner.di.MediaWrites
import pl.przeor.photocleaner.geo.meta.ExifWriter
import pl.przeor.photocleaner.geo.meta.MetadataReader
import pl.przeor.photocleaner.geo.meta.Mp4GpsWriter
import pl.przeor.photocleaner.geo.meta.Parsers
import pl.przeor.photocleaner.geo.meta.RandomAccessTarget
import pl.przeor.photocleaner.geo.model.GpsData
import pl.przeor.photocleaner.geo.model.MediaFile
import pl.przeor.photocleaner.geo.safety.BackupStore
import pl.przeor.photocleaner.geo.safety.SafeWriter
import pl.przeor.photocleaner.geo.scan.MediaTypes
import pl.przeor.photocleaner.timeline.PendingWrites
import pl.przeor.photocleaner.timeline.io.FileTimes
import java.io.File
import java.io.IOException

/**
 * Writes a GPS position into a file, in place: either copied from a proposed source file (Match)
 * or chosen by hand on the map. Nothing else is written; in particular the capture date of the
 * target stays as it was. Photos get EXIF position tags, videos get a `©xyz` atom.
 *
 * Every write goes through [SafeWriter]: the original is saved first, the result is read back, and
 * a write that fails or is cut short is rolled back – at once, or by [recover] on the next start.
 * The last write can be taken back with [undo], as long as the file is still what that write left.
 *
 * A write stamps the file with the present moment, and gallery apps date a video – and a photo
 * without a date of its own – by that stamp: a file that only received a position would move to
 * today. So the modification time the file had is given back to it after a write and after an
 * undo, where the app can do that (see [FileTimes]: the file has a path and the app has access
 * to all files). Elsewhere the time is left as the write set it.
 *
 * The Duplicates part tells a file it has read by its size and that time, and a position may
 * leave the size as it was. So before the time is given back, that part is made to forget the
 * file ([forget]): in that order, and inside the write, so that at no point – whenever the app
 * is closed – the file has its old time back while what was read from it before still stands.
 * When it cannot be made to forget, the time is not given back: the stamp of the write is then
 * what tells the file from the one that was read.
 *
 * The Timeline part writes to the same files. Every write, undo and repair of either part holds
 * [MediaWrites], so they never overlap. What either part could not finish on a file – Timeline a
 * save, this class a write it could not take back – is settled before this class touches the file
 * (see [PendingWrites.finish]): until then the file may be incomplete, and the next start would
 * settle it over the position written here.
 */
class FixOperations(
    private val context: Context,
    /**
     * Has the Duplicates part drop what it keeps of the file at the given address, before
     * anything else of it is written to the cache; false when that could not be done.
     */
    private val forget: (Uri) -> Boolean = { true },
) {

    /**
     * A finished write: the position now in the file and what takes the write back. For a video
     * that is the position as the video stores it (see [Mp4GpsWriter.stored]), not the one asked
     * for: this is what is shown, and what the file passes on when it is proposed for the next one.
     * [fileTime] says what became of the file's modification time: null when the app could not
     * tell the time the file had, so that it was not there to give back.
     */
    class Written(
        val gps: GpsData,
        internal val done: SafeWriter.Done,
        /** The modification time the file had before the write, for [undo] to give back. */
        internal val modifiedBefore: Long? = null,
        internal val mime: String = "",
        val fileTime: FileTimes.Result? = null,
        /** The modification time the write left the file with, once [modifiedBefore] was given back or was not; null when the app cannot tell. */
        internal val modifiedAfter: Long? = null,
    ) {
        /** What [leftAlone] found when it last looked at the file. */
        private var untouched = false

        /**
         * Whether nothing but what this write left is in the file an [undo] is about to put
         * back, so that afterwards it is the file that had [modifiedBefore]. [modifiedNow] asks
         * for the modification time the file has now.
         *
         * A photo is put back whole, and only while it is all the write left: nothing of anybody
         * else's is in it afterwards. Of a video the undo puts back the ranges the write changed
         * and nothing else, so what another program changed outside them since stays. The file's
         * time says so: it is then no longer [modifiedAfter].
         *
         * That is asked at every attempt for as long as the write is marked as verified: an
         * attempt that could not even open the file says nothing about the file the next one
         * finds. The mark goes right before an undo writes to the file ([BackupStore.reopen]).
         * From then on the undo may have stamped the file itself, so the answer it started with
         * stands, also at the next attempt when this one fails.
         */
        internal fun leftAlone(modifiedNow: () -> Long?): Boolean {
            if (done.entry.kind == BackupStore.Kind.WHOLE_FILE) return true
            if (done.entry.isCommitted) untouched = leftAsWritten(modifiedAfter, modifiedNow())
            return untouched
        }
    }

    private val videoWritable = setOf("video/mp4", "video/quicktime", "video/3gpp")

    private val store = GeoBackups.store(context)
    private val writer = GeoBackups.writer(context, store)

    /** Null when metadata can be written to [file]; otherwise a user-facing reason. */
    fun writeBlocker(file: MediaFile): String? {
        val mime = MediaTypes.effectiveMime(file.name, file.mime)
        return if (file.isVideo) {
            if (mime in videoWritable) null else "Metadata can only be written to MP4/MOV/3GP (this file: $mime)"
        } else {
            if (mime in ExifWriter.WRITABLE_MIME_TYPES) null else "EXIF can only be written to JPEG, PNG and WebP (this file: $mime)"
        }
    }

    /**
     * Copies the position of [source] into [target]. Between two photos the EXIF position tags are
     * copied verbatim, which keeps their full precision.
     */
    fun copyFrom(target: MediaFile, source: MediaFile): Written = MediaWrites.exclusive {
        val gps = source.gps ?: throw IOException("The selected file has no GPS position")
        writeBlocker(target)?.let { throw IOException(it) }
        val sourceTags = if (target.isVideo || source.isVideo) emptyMap() else ExifWriter.readTags(context, source.uri, ExifWriter.GPS_TAGS)
        write(target, gps, sourceTags)
    }

    /** Writes a position chosen by hand into [target]. */
    fun setLocation(target: MediaFile, gps: GpsData): Written = MediaWrites.exclusive {
        writeBlocker(target)?.let { throw IOException(it) }
        write(target, gps, emptyMap())
    }

    /**
     * Takes [written] back: the file becomes, byte for byte, what it was before that write. Throws
     * [pl.przeor.photocleaner.geo.safety.FileChangedException] and leaves the file alone when it
     * has been changed since, for example by a new date set in the Timeline part, and
     * [pl.przeor.photocleaner.geo.safety.UndoLostException] when what takes the write back is
     * gone: after either, the undo cannot work any more.
     *
     * Returns what became of the file's modification time, as [Written.fileTime] does; null also
     * when the file had been put back before this was called, or has been written to by
     * somebody else since the position went in, and its time is left alone.
     */
    fun undo(written: Written): FileTimes.Result? = MediaWrites.exclusive {
        val done = written.done
        val uri = Uri.parse(done.entry.target)
        // An undo that failed half-way left its entry counting as an unfinished write, and that is
        // what settling the unfinished writes of this file completes – here, below, or in the
        // Timeline part before a write of its own, while this screen was not even open. The file is
        // then as it was before the position was written, which the undo itself would take for a
        // change made by someone else, and refuse. So what became of it is asked first, and again
        // after the settling; the answer needs neither the entry nor the file.
        // An undo found finished here was finished some time ago. What has been written to the
        // file since – a date in the Timeline part, with a file time of its own – is not known,
        // so its time is not touched.
        if (writer.undoFinished(done)) {
            forgetQuietly(uri)
            return@exclusive null
        }
        // Asked before anything below writes to the file: when somebody else has written to it
        // since the position went in, its old time is not its own any more.
        val leftAlone = written.leftAlone { FileTimes.modified(context, uri) }
        PendingWrites.finish(context, uri)
        if (!writer.undoFinished(done)) open(uri).use { writer.undo(it, done) }
        // The file was put back just now, with every other write kept out. Unless somebody else
        // wrote to it since the position went in, it is byte for byte what it was before that,
        // so the time it had then is its own again.
        keepModified(uri, written.mime, written.modifiedBefore.takeIf { leftAlone })
    }

    /**
     * Finishes what an earlier run could not: files left half-written by a write that was cut short
     * (the process was killed, the storage failed) are put back as they were. Returns one note per
     * such file for the user. Also clears the safety copies nobody needs any more.
     */
    fun recover(): List<String> = MediaWrites.exclusive {
        val notes = ArrayList<String>()
        for (restored in writer.restoreUnfinished { open(Uri.parse(it)) }) {
            notes += when (restored.outcome) {
                SafeWriter.Restored.Outcome.PUT_BACK -> "A write to ${restored.name} was interrupted. The file was put back as it was before."
                SafeWriter.Restored.Outcome.FAILED -> {
                    val failure = restored.failure
                    "A write to ${restored.name} was interrupted and the file could not be put back yet " +
                        "(${failure?.message ?: failure?.javaClass?.simpleName}). " +
                        (if (restored.note.isEmpty()) "The app keeps a copy of the original and tries" else "The app tries") +
                        " again the next time it starts." + restored.note
                }
                SafeWriter.Restored.Outcome.REPLACED ->
                    "A write to ${restored.name} was interrupted, and the file has been replaced with another one since, so it was left as it is." + restored.note
                SafeWriter.Restored.Outcome.DAMAGED ->
                    "A write to ${restored.name} was interrupted and the safety copy is damaged, so the file could not be put back. " +
                        "Check ${restored.name}." + restored.note
                SafeWriter.Restored.Outcome.GONE ->
                    "A write to ${restored.name} was interrupted, and the file has been deleted since." + restored.note
                SafeWriter.Restored.Outcome.COMPLETED ->
                    "A write to ${restored.name} was interrupted and the safety copy of the original is damaged, so the file could not be put back. " +
                        "The write was completed instead: ${restored.name} now holds the position that was being written."
            }
        }
        val unreadable = store.unreadable()
        if (unreadable > 0) {
            notes += (if (unreadable == 1) "The record of an interrupted write cannot be read" else "The records of $unreadable interrupted writes cannot be read") +
                ", so the app cannot tell which file to put back. The safety copy is kept and the app tries again the next time it starts."
        }
        store.sweep()
        notes
    }

    private fun write(target: MediaFile, gps: GpsData, sourceTags: Map<String, String>): Written {
        // What the file will hold is known before anything is written, and so is a position it cannot hold.
        val stored = if (target.isVideo) Mp4GpsWriter.stored(gps) else gps
        // Also puts the original back after an earlier write to this very file that could not be rolled back then.
        PendingWrites.finish(context, target.uri)
        // Asked after the settling above, which may have written to the file itself, and before
        // the write, which leaves the present moment as the file's time.
        val modifiedBefore = FileTimes.modified(context, target.uri)
        val mime = MediaTypes.effectiveMime(target.name, target.mime)
        val done = open(target.uri).use { file ->
            val uri = target.uri.toString()
            if (target.isVideo) {
                val expected = Mp4GpsWriter.iso6709(gps.latitude, gps.longitude)
                writer.patch(
                    target = file,
                    uri = uri,
                    name = target.name,
                    plan = {
                        refuseToReplace(target, Mp4GpsWriter.positionHeld(it))
                        Mp4GpsWriter.plan(it, gps.latitude, gps.longitude)
                    },
                    verify = {
                        if (Mp4GpsWriter.readLocation(it) != expected) throw IOException("The position does not read back from the video")
                    },
                )
            } else {
                writer.replace(file, uri, target.name) { original ->
                    refuseToReplace(target, MetadataReader.readGps(ExifInterface(original)))
                    val work = File(context.cacheDir, "exif_${System.nanoTime()}.tmp")
                    try {
                        ExifWriter.prepare(original, work, gps, sourceTags)
                    } catch (e: Throwable) {
                        work.delete()
                        throw e
                    }
                    work
                }
            }
        }
        // Only now that the file is closed: closing it is what makes the provider look at it again.
        val fileTime = keepModified(target.uri, mime, modifiedBefore)
        return Written(stored, done, modifiedBefore, mime, fileTime, FileTimes.modified(context, target.uri))
    }

    /**
     * Called once the file at [uri] holds something else than it did – after a write and after
     * an undo. Has the Duplicates part forget the file, then gives it the modification time it
     * had before ([modifiedBefore]) and returns what became of that. Null, with the time left as
     * it is, when [modifiedBefore] is: the app could not tell it, for the reasons for which it
     * cannot set one either, or the time is not the file's own any more.
     */
    private fun keepModified(uri: Uri, mime: String, modifiedBefore: Long?): FileTimes.Result? =
        timeGivenBack(forgetQuietly(uri), modifiedBefore) { FileTimes.apply(context, uri, mime, it) }

    /** [forget], which must not make a write that is done and verified look failed: that would cost its undo. */
    private fun forgetQuietly(uri: Uri): Boolean = runCatching { forget(uri) }.getOrDefault(false)

    /**
     * Throws when [target] holds a position the scan did not find – [found] is what the file
     * itself says, read through the descriptor the write goes through, which nothing is taken
     * out of. The scan may have been handed the file without its position; the write would then
     * replace a real one without anybody having seen it.
     */
    private fun refuseToReplace(target: MediaFile, found: GpsData?) {
        val missed = positionTheScanMissed(target.gps, found) ?: return
        throw IOException(
            "${target.name} already has a position (${missed.format()}) that could not be read when the folder was scanned, " +
                "so nothing was written. Scan the folder again",
        )
    }

    private fun open(uri: Uri): RandomAccessTarget = GeoBackups.open(context, uri)
}

/**
 * The position a file turns out to hold ([found]) when the scan knew of none ([known] is null):
 * one that must not be written over unseen. Null when there is nothing of the kind – the file has
 * no position, or `0, 0`, which is what the scan offers to replace.
 */
internal fun positionTheScanMissed(known: GpsData?, found: GpsData?): GpsData? = found?.takeIf { known == null && !it.isZero }

/**
 * What becomes of a file's modification time after a write or an undo: [giveBack] sets it to
 * [modifiedBefore] and says how that went. Not asked when there is no time to give back (null),
 * nor when the Duplicates part could not be made to forget the file ([rowDropped] is false):
 * with the old time back, and the size as it was, what that part read from the file before
 * would pass for the file as it is now. The time is then left as the write set it, and that is
 * reported as a time that could not be kept.
 */
internal fun timeGivenBack(rowDropped: Boolean, modifiedBefore: Long?, giveBack: (Long) -> FileTimes.Result): FileTimes.Result? = when {
    modifiedBefore == null -> null
    !rowDropped -> FileTimes.Result.FAILED
    else -> giveBack(modifiedBefore)
}

/**
 * Whether a file that has the modification time [modifiedNow] is still as a write left it,
 * with [modifiedAfter]. Not when either is unknown: nothing then says that nobody wrote to it.
 */
internal fun leftAsWritten(modifiedAfter: Long?, modifiedNow: Long?): Boolean = modifiedAfter != null && modifiedNow == modifiedAfter
