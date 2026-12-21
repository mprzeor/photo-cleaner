package pl.przeor.photocleaner.timeline.meta

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import pl.przeor.photocleaner.timeline.io.ContentDigest
import pl.przeor.photocleaner.timeline.io.SafOps
import pl.przeor.photocleaner.timeline.io.SafeReplace
import java.io.File
import java.io.IOException
import java.time.ZoneId

/**
 * Writes the capture date into the EXIF block of a photo by rewriting the file. This is the path
 * for photos that lack the fields [ExifInPlaceWriter] could overwrite: ExifInterface has to rebuild
 * the whole file to add them.
 *
 * The rewrite happens on a private copy, which is checked (the date reads back, the image still
 * decodes to the same size) and only then written over the original through [SafeReplace], so a
 * write cut short by the app being killed is completed on the next start instead of leaving a
 * truncated photo.
 */
object ExifDateWriter {
    /** ExifInterface can only save JPEG, PNG and WebP. */
    val WRITABLE_MIME_TYPES = setOf("image/jpeg", "image/png", "image/webp")

    /** Date tags in groups of (date, offset, sub-second). */
    private val DATE_GROUPS = listOf(
        Triple(ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_OFFSET_TIME_ORIGINAL, ExifInterface.TAG_SUBSEC_TIME_ORIGINAL),
        Triple(ExifInterface.TAG_DATETIME_DIGITIZED, ExifInterface.TAG_OFFSET_TIME_DIGITIZED, ExifInterface.TAG_SUBSEC_TIME_DIGITIZED),
        Triple(ExifInterface.TAG_DATETIME, ExifInterface.TAG_OFFSET_TIME, ExifInterface.TAG_SUBSEC_TIME),
    )

    /**
     * Writes [epochMillis] as local time in [zone]; the zone goes into the `OffsetTime*` tags (EXIF 2.31).
     * The untouched original is copied to [backup] first, so the change can be undone.
     * Returns what it takes to undo it.
     */
    fun write(context: Context, target: Uri, name: String, epochMillis: Long, zone: ZoneId, backup: File): DateWriter.Undo.Original {
        val work = SafeReplace.newWorkFile(context)
        try {
            SafOps.copyToFile(context.contentResolver, target, work)
            work.copyTo(backup, overwrite = true)
            val sizeBefore = imageSize(work)
            val exif = ExifInterface(work.absolutePath)
            applyDate(exif, epochMillis, zone)
            try {
                exif.saveAttributes()
            } catch (e: IOException) {
                throw IOException("EXIF write failed: ${e.message}", e)
            }
            val written = MetadataReader.readDate(ExifInterface(work.absolutePath))?.epochMillis
                ?: throw IOException("No capture date in EXIF after writing")
            if (Math.floorDiv(written, 1000L) != Math.floorDiv(epochMillis, 1000L)) {
                throw IOException("The written date differs from the requested one")
            }
            if (sizeBefore != null && imageSize(work) != sizeBefore) {
                throw IOException("The rewritten photo no longer decodes like the original")
            }
            val digest = ContentDigest.of(work)
            val original = ContentDigest.of(backup)
            SafeReplace.commit(context, target, name, work, replaces = original)
            return DateWriter.Undo.Original(backup, digest, original)
        } finally {
            work.delete() // already consumed when the commit went through
        }
    }

    /** Pixel size of the image in [file], or null when it cannot be decoded. */
    private fun imageSize(file: File): Pair<Int, Int>? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, options)
        return if (options.outWidth > 0 && options.outHeight > 0) options.outWidth to options.outHeight else null
    }

    private fun applyDate(exif: ExifInterface, epochMillis: Long, zone: ZoneId) {
        val formatted = Parsers.formatExifDate(epochMillis, zone)
        val offset = Parsers.formatExifOffset(epochMillis, zone)
        for ((dateTag, offsetTag, subSecTag) in DATE_GROUPS) {
            exif.setAttribute(dateTag, formatted)
            exif.setAttribute(offsetTag, offset)
            exif.setAttribute(subSecTag, null)
        }
    }
}
