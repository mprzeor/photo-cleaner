package pl.przeor.photocleaner.thumbnails

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.annotation.RequiresApi
import androidx.core.graphics.scale
import androidx.exifinterface.media.ExifInterface
import pl.przeor.photocleaner.di.MediaWrites
import pl.przeor.photocleaner.geo.io.MediaAccess
import pl.przeor.photocleaner.timeline.io.FileTimes
import pl.przeor.photocleaner.timeline.io.SafOps
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

/**
 * Makes the smaller copy of one photo. The original is only ever opened for reading, once, to
 * copy it into the app's cache; everything else is done to that copy.
 */
class ThumbnailMaker(private val context: Context) {

    /** Puts the thumbnail of [photo] into [folder]; false when there is a file of its name already, which stays as it is. */
    @RequiresApi(Build.VERSION_CODES.Q)
    fun make(photo: SafOps.ChildDoc, folder: File): Boolean {
        val thumb = File(folder, ThumbnailNames.thumbOf(photo.name))
        if (thumb.exists()) return false
        if (!folder.isDirectory && !folder.mkdirs()) throw IOException("Cannot create the folder $folder")
        val original = File(context.cacheDir, "thumbnail-original")
        // Under its real name only once it is complete: a file of that name is never made again.
        val work = File(folder, ".${thumb.name}.tmp")
        try {
            val modified = MediaWrites.reading {
                copyOriginal(photo.uri, original)
                FileTimes.modified(context, photo.uri) ?: photo.lastModified
            }
            shrink(original, work)
            if (!FileTimes.setModified(work, modified)) throw IOException("The modification time cannot be set")
            if (!work.renameTo(thumb)) throw IOException("Cannot save ${thumb.name}")
        } finally {
            original.delete()
            work.delete()
        }
        MediaScannerConnection.scanFile(context, arrayOf(thumb.path), null, null)
        return true
    }

    private fun copyOriginal(photo: Uri, copy: File) {
        // The one way to read a photo with its location that does not open it for writing.
        val descriptor = MediaAccess.openVia(context, photo, MediaAccess.Route.MEDIA_STORE_ORIGINAL)
            ?: throw IOException("Android does not give access to the photo with its location")
        val size = descriptor.statSize
        ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input -> copy.outputStream().use { input.copyTo(it) } }
        if (copy.length() != size) throw IOException("The photo could not be read to the end")
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun shrink(original: File, thumb: File) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(original.path, bounds)
        if (bounds.outMimeType != "image/jpeg") return writeWithExif(original, encode(decodeUpright(original)), thumb)
        val metadata = original.inputStream().use(JpegMetadata::read)
        val jpeg = encode(decodeAsStored(original, bounds))
        // A photo that is small already is saved anew only to save space: without its motion video and gain map.
        val small = maxOf(bounds.outWidth, bounds.outHeight) <= ThumbnailNames.MAX_SIDE
        if (small && metadata.size + jpeg.size >= original.length()) {
            original.copyTo(thumb, overwrite = true)
        } else {
            thumb.outputStream().use { JpegMetadata.write(metadata, jpeg, it) }
        }
    }

    /** The photo as its pixels are stored, not turned: its EXIF, which says how to turn it, is kept. */
    private fun decodeAsStored(original: File, bounds: BitmapFactory.Options): Bitmap {
        val (width, height) = ThumbnailNames.fit(bounds.outWidth, bounds.outHeight)
        val options = BitmapFactory.Options().apply {
            inSampleSize = Integer.highestOneBit(maxOf(bounds.outWidth, bounds.outHeight) / ThumbnailNames.MAX_SIDE)
        }
        val decoded = BitmapFactory.decodeFile(original.path, options) ?: throw IOException("The photo cannot be decoded")
        return decoded.scale(width, height)
    }

    /** A photo of another format than JPEG, turned the way it is to be seen. */
    @RequiresApi(Build.VERSION_CODES.Q)
    private fun decodeUpright(original: File): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(original)) { decoder, info, _ ->
            val (width, height) = ThumbnailNames.fit(info.size.width, info.size.height)
            decoder.setTargetSize(width, height)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }

    private fun encode(bitmap: Bitmap): ByteArray {
        // Without the HDR gain map: its marks in the metadata would not fit those of the original.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) bitmap.gainmap = null
        val jpeg = ByteArrayOutputStream()
        if (!bitmap.compress(Bitmap.CompressFormat.JPEG, QUALITY, jpeg)) throw IOException("The thumbnail cannot be encoded")
        return jpeg.toByteArray()
    }

    companion object {
        private const val QUALITY = 90

        /** HEIC, PNG and WebP keep their EXIF in ways of their own, so it is carried over field by field. */
        internal fun writeWithExif(original: File, jpeg: ByteArray, thumb: File) {
            val from = ExifInterface(original)
            // As bytes: ExifInterface takes XMP it is given as text for ASCII.
            val xmp = from.getAttributeBytes(ExifInterface.TAG_XMP)?.let(JpegMetadata::ofXmp) ?: ByteArray(0)
            thumb.outputStream().use { JpegMetadata.write(xmp, jpeg, it) }
            val to = ExifInterface(thumb)
            for (tag in EXIF_TAGS) from.getAttribute(tag)?.let { to.setAttribute(tag, it) }
            to.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
            to.saveAttributes()
        }

        internal val EXIF_TAGS = listOf(
            ExifInterface.TAG_DATETIME, ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_DATETIME_DIGITIZED,
            ExifInterface.TAG_OFFSET_TIME, ExifInterface.TAG_OFFSET_TIME_ORIGINAL, ExifInterface.TAG_OFFSET_TIME_DIGITIZED,
            ExifInterface.TAG_SUBSEC_TIME, ExifInterface.TAG_SUBSEC_TIME_ORIGINAL, ExifInterface.TAG_SUBSEC_TIME_DIGITIZED,
            ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL, ExifInterface.TAG_SOFTWARE, ExifInterface.TAG_LENS_MAKE, ExifInterface.TAG_LENS_MODEL,
            ExifInterface.TAG_ARTIST, ExifInterface.TAG_COPYRIGHT, ExifInterface.TAG_IMAGE_DESCRIPTION, ExifInterface.TAG_USER_COMMENT,
            ExifInterface.TAG_EXPOSURE_TIME, ExifInterface.TAG_F_NUMBER, ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
            ExifInterface.TAG_EXPOSURE_PROGRAM, ExifInterface.TAG_EXPOSURE_BIAS_VALUE, ExifInterface.TAG_EXPOSURE_MODE,
            ExifInterface.TAG_METERING_MODE, ExifInterface.TAG_FLASH, ExifInterface.TAG_WHITE_BALANCE, ExifInterface.TAG_DIGITAL_ZOOM_RATIO,
            ExifInterface.TAG_FOCAL_LENGTH, ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, ExifInterface.TAG_IMAGE_UNIQUE_ID,
            ExifInterface.TAG_GPS_LATITUDE, ExifInterface.TAG_GPS_LATITUDE_REF, ExifInterface.TAG_GPS_LONGITUDE, ExifInterface.TAG_GPS_LONGITUDE_REF,
            ExifInterface.TAG_GPS_ALTITUDE, ExifInterface.TAG_GPS_ALTITUDE_REF, ExifInterface.TAG_GPS_TIMESTAMP, ExifInterface.TAG_GPS_DATESTAMP,
            ExifInterface.TAG_GPS_IMG_DIRECTION, ExifInterface.TAG_GPS_IMG_DIRECTION_REF, ExifInterface.TAG_GPS_SPEED, ExifInterface.TAG_GPS_SPEED_REF,
            ExifInterface.TAG_GPS_PROCESSING_METHOD, ExifInterface.TAG_GPS_H_POSITIONING_ERROR,
        )
    }
}
