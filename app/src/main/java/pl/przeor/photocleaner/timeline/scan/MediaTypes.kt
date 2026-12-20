package pl.przeor.photocleaner.timeline.scan

import java.util.Locale

/** Decides what counts as a photo / video, by MIME type with a file-extension fallback. */
object MediaTypes {
    private val IMAGE_EXTENSIONS = setOf(
        "jpg", "jpeg", "jpe", "png", "webp", "heic", "heif", "dng", "tif", "tiff", "gif", "bmp", "avif",
        "cr2", "cr3", "nef", "arw", "raf", "orf", "rw2", "pef",
    )
    private val VIDEO_EXTENSIONS = setOf("mp4", "m4v", "mov", "3gp", "3gpp", "3g2", "mkv", "webm", "avi", "mts", "m2ts")

    /** Containers in the ISO base media file family, whose dates live in the `mvhd` atom. */
    private val ISO_BMFF_EXTENSIONS = setOf("mp4", "m4v", "mov", "3gp", "3gpp", "3g2")
    private val ISO_BMFF_MIME_TYPES = setOf("video/mp4", "video/x-m4v", "video/quicktime", "video/3gpp", "video/3gpp2")

    /** HEIF containers (ISO BMFF with the image and its EXIF stored as items). */
    private val HEIF_EXTENSIONS = setOf("heic", "heif", "avif")
    private val HEIF_MIME_TYPES = setOf("image/heic", "image/heif", "image/avif")

    private val MIME_BY_EXTENSION = mapOf(
        "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "jpe" to "image/jpeg",
        "png" to "image/png", "webp" to "image/webp", "gif" to "image/gif", "bmp" to "image/bmp",
        "heic" to "image/heic", "heif" to "image/heif", "dng" to "image/x-adobe-dng",
        "tif" to "image/tiff", "tiff" to "image/tiff", "avif" to "image/avif",
        "mp4" to "video/mp4", "m4v" to "video/mp4", "mov" to "video/quicktime",
        "3gp" to "video/3gpp", "3gpp" to "video/3gpp", "3g2" to "video/3gpp2", "mkv" to "video/x-matroska",
        "webm" to "video/webm", "avi" to "video/x-msvideo", "mts" to "video/mp2t", "m2ts" to "video/mp2t",
    )

    fun extension(name: String): String {
        val dot = name.lastIndexOf('.')
        return if (dot > 0 && dot < name.length - 1) name.substring(dot + 1).lowercase(Locale.ROOT) else ""
    }

    fun isVideo(name: String, mime: String?): Boolean =
        (mime != null && mime.startsWith("video/")) || extension(name) in VIDEO_EXTENSIONS

    fun isImage(name: String, mime: String?): Boolean =
        (mime != null && mime.startsWith("image/")) || extension(name) in IMAGE_EXTENSIONS

    fun isMedia(name: String, mime: String?): Boolean = isVideo(name, mime) || isImage(name, mime)

    fun isIsoBmff(name: String, mime: String?): Boolean =
        mime in ISO_BMFF_MIME_TYPES || extension(name) in ISO_BMFF_EXTENSIONS

    fun isHeif(name: String, mime: String?): Boolean =
        mime in HEIF_MIME_TYPES || extension(name) in HEIF_EXTENSIONS

    /** The provider sometimes reports a generic MIME type; prefer one derived from the extension in that case. */
    fun effectiveMime(name: String, mime: String?): String {
        val specific = mime?.takeIf { it.startsWith("image/") || it.startsWith("video/") }
        return specific ?: MIME_BY_EXTENSION[extension(name)] ?: (mime ?: "application/octet-stream")
    }
}
