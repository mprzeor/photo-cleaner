package pl.przeor.photocleaner.geo

import androidx.exifinterface.media.ExifInterface
import pl.przeor.photocleaner.files.FileTimes
import pl.przeor.photocleaner.files.SafeWriter
import pl.przeor.photocleaner.geo.meta.ExifWriter
import pl.przeor.photocleaner.geo.meta.MetadataReader
import pl.przeor.photocleaner.geo.meta.Mp4GpsWriter
import pl.przeor.photocleaner.geo.meta.withTarget
import pl.przeor.photocleaner.geo.model.GpsData
import pl.przeor.photocleaner.geo.model.MediaFile
import java.io.IOException

/**
 * Writes a GPS position into a file: either copied from a proposed source file (Match) or chosen
 * by hand on the map. Nothing else is written; in particular the capture date of the target stays
 * as it was. Photos get EXIF position tags, videos get a `©xyz` atom.
 *
 * Every write goes through [SafeWriter]. The file keeps the modification time it had: Gallery
 * dates a video by it, so one that only received a position would move to today.
 */
class FixOperations(private val writer: SafeWriter) {

    /**
     * A finished write: the position now in the file and what takes the write back. For a video
     * that is the position as the video stores it (see [Mp4GpsWriter.stored]), not the one asked
     * for: this is what is shown, and what the file passes on when it is proposed for the next one.
     */
    class Written(val gps: GpsData, internal val done: SafeWriter.Written) {
        val fileTime: FileTimes.Result get() = done.fileTime
    }

    private val videoWritable = setOf("video/mp4", "video/quicktime", "video/3gpp")

    /** Null when metadata can be written to [file]; otherwise a user-facing reason. */
    fun writeBlocker(file: MediaFile): String? {
        val mime = file.mime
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
    fun copyFrom(target: MediaFile, source: MediaFile): Written {
        val gps = source.gps ?: throw IOException("The selected file has no GPS position")
        val sourceTags = if (target.isVideo || source.isVideo) emptyMap() else ExifWriter.readTags(source.file, ExifWriter.GPS_TAGS)
        return write(target, gps, sourceTags)
    }

    /** Writes a position chosen by hand into [target]. */
    fun setLocation(target: MediaFile, gps: GpsData): Written = write(target, gps, emptyMap())

    /** Whether [undo] can still take [written] back. */
    fun canUndo(written: Written): Boolean = writer.canUndo(written.done)

    /** Takes [written] back (see [SafeWriter.undo]) and says whether the file has its modification time back. */
    fun undo(written: Written): FileTimes.Result = writer.undo(written.done)

    /** Drops what an undo of [written] would need. */
    fun forget(written: Written) = writer.forget(written.done)

    private fun write(target: MediaFile, gps: GpsData, sourceTags: Map<String, String>): Written {
        writeBlocker(target)?.let { throw IOException(it) }
        // What the file will hold is known before anything is written, and so is a position it cannot hold.
        val stored = if (target.isVideo) Mp4GpsWriter.stored(gps) else gps
        val held = if (target.isVideo) withTarget(target.file, block = Mp4GpsWriter::positionHeld) else MetadataReader.readGps(ExifInterface(target.file))
        positionTheScanMissed(target.gps, held)?.let {
            throw IOException("${target.name} already has a position (${it.format()}) that the scan did not find, so nothing was written. Scan the folder again")
        }
        val done = writer.write(target.file) { copy ->
            if (target.isVideo) {
                withTarget(copy, write = true) { Mp4GpsWriter.writeLocation(it, gps.latitude, gps.longitude) }
            } else {
                ExifWriter.write(copy, gps, sourceTags)
            }
        }
        return Written(stored, done)
    }
}

/**
 * The position a file turns out to hold ([found]) when the scan knew of none ([known] is null):
 * one that must not be written over unseen. Null when there is nothing of the kind – the file has
 * no position, or `0, 0`, which is what the scan offers to replace.
 */
internal fun positionTheScanMissed(known: GpsData?, found: GpsData?): GpsData? = found?.takeIf { known == null && !it.isZero }
