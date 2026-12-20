package pl.przeor.photocleaner.geo.scan

import java.util.Locale

/** Decides what counts as a photo / video, by MIME type with a file-extension fallback. */
object MediaTypes {
    private val IMAGE_EXTENSIONS = setOf(
        "jpg", "jpeg", "jpe", "png", "webp", "heic", "heif", "dng", "tif", "tiff", "gif", "bmp", "avif",
        "cr2", "cr3", "nef", "arw", "raf", "orf", "rw2", "pef",
    )
    private val VIDEO_EXTENSIONS = setOf("mp4", "mov", "m4v", "3gp", "3gpp", "mkv", "webm", "avi", "mts", "m2ts")

    private val MIME_BY_EXTENSION = mapOf(
        "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "jpe" to "image/jpeg",
        "png" to "image/png", "webp" to "image/webp", "gif" to "image/gif", "bmp" to "image/bmp",
        "heic" to "image/heic", "heif" to "image/heif", "dng" to "image/x-adobe-dng",
        "tif" to "image/tiff", "tiff" to "image/tiff", "avif" to "image/avif",
        "mp4" to "video/mp4", "m4v" to "video/mp4", "mov" to "video/quicktime",
        "3gp" to "video/3gpp", "3gpp" to "video/3gpp", "mkv" to "video/x-matroska",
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

    /** The provider sometimes reports a generic MIME type; prefer one derived from the extension in that case. */
    fun effectiveMime(name: String, mime: String?): String {
        val specific = mime?.takeIf { it.startsWith("image/") || it.startsWith("video/") }
        return specific ?: MIME_BY_EXTENSION[extension(name)] ?: (mime ?: "application/octet-stream")
    }
}
