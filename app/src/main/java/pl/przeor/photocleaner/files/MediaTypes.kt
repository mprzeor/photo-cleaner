package pl.przeor.photocleaner.files

import java.util.Locale

/** Decides by the ending of its name what is a photo and what is a video. */
object MediaTypes {
    private val MIME_BY_EXTENSION = mapOf(
        "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "jpe" to "image/jpeg",
        "png" to "image/png", "webp" to "image/webp", "gif" to "image/gif", "bmp" to "image/bmp",
        "heic" to "image/heic", "heif" to "image/heif", "avif" to "image/avif",
        "tif" to "image/tiff", "tiff" to "image/tiff",
        "dng" to "image/x-adobe-dng", "cr2" to "image/x-canon-cr2", "cr3" to "image/x-canon-cr3",
        "nef" to "image/x-nikon-nef", "arw" to "image/x-sony-arw", "raf" to "image/x-fuji-raf",
        "orf" to "image/x-olympus-orf", "rw2" to "image/x-panasonic-rw2", "pef" to "image/x-pentax-pef",
        "mp4" to "video/mp4", "m4v" to "video/mp4", "mov" to "video/quicktime",
        "3gp" to "video/3gpp", "3gpp" to "video/3gpp", "3g2" to "video/3gpp2", "mkv" to "video/x-matroska",
        "webm" to "video/webm", "avi" to "video/x-msvideo", "mts" to "video/mp2t", "m2ts" to "video/mp2t",
        "mpg" to "video/mpeg", "mpeg" to "video/mpeg",
    )

    /** Containers in the ISO base media file family, whose dates live in the `mvhd` atom. */
    private val ISO_BMFF = setOf("video/mp4", "video/quicktime", "video/3gpp", "video/3gpp2")

    /** HEIF containers (ISO BMFF with the image and its EXIF stored as items). */
    private val HEIF = setOf("image/heic", "image/heif", "image/avif")

    fun extension(name: String): String {
        val dot = name.lastIndexOf('.')
        return if (dot > 0 && dot < name.length - 1) name.substring(dot + 1).lowercase(Locale.ROOT) else ""
    }

    fun mimeOf(name: String): String = MIME_BY_EXTENSION[extension(name)] ?: "application/octet-stream"

    fun isVideo(name: String): Boolean = mimeOf(name).startsWith("video/")

    fun isImage(name: String): Boolean = mimeOf(name).startsWith("image/")

    fun isMedia(name: String): Boolean = isVideo(name) || isImage(name)

    fun isIsoBmff(mime: String): Boolean = mime in ISO_BMFF

    fun isHeif(mime: String): Boolean = mime in HEIF
}
