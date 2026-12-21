package pl.przeor.photocleaner.data.media

import android.content.ContentResolver
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore

/** Helpers around the system (MediaStore) Trash that gallery apps show as the bin. */
object SystemTrash {

    /**
     * Absolute paths of every image currently in the system Trash, as the files are on disk: the
     * OS renames a trashed file in place to ".trashed-<expiry>-<name>". The path a file had
     * before is not among them. That name is free again, and a file that has it now is another
     * one – a photo copied back, or restored from a backup – which is not in the Trash. Best
     * effort: empty when photo access is not granted or the device predates the Trash
     * (Android < 11).
     */
    fun trashedImagePaths(resolver: ContentResolver): Set<String> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return emptySet()
        val out = HashSet<String>()
        val args = Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_ONLY)
        }
        try {
            resolver.query(
                MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL),
                arrayOf(MediaStore.MediaColumns.DATA),
                args,
                null,
            )?.use { c ->
                while (c.moveToNext()) c.getString(0)?.let(out::add)
            }
        } catch (_: Exception) {
            // No access to the Trash listing: what was collected so far (possibly nothing) is the answer.
        }
        return out
    }

    /**
     * Whether the given MediaStore item is currently in the Trash.
     * Null when it cannot be determined (old Android, item gone, no access).
     */
    fun isTrashed(resolver: ContentResolver, mediaUri: Uri): Boolean? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val args = Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
        }
        return runCatching {
            resolver.query(
                mediaUri,
                arrayOf(MediaStore.MediaColumns.IS_TRASHED),
                args,
                null,
            )?.use { c -> if (c.moveToFirst()) c.getInt(0) == 1 else null }
        }.getOrNull()
    }

    /**
     * [images] without the ones that sit in the Trash: those whose file, going by its document
     * id, is at one of [trashedPaths] (see [trashedImagePaths]). The folder scan already skips
     * the hidden names the Trash gives its files; this catches a trashed file that is listed all
     * the same. A file is told by where it is: one that only has the name a trashed file used to
     * have stays in.
     */
    fun withoutTrashed(images: List<ImageEntry>, trashedPaths: Set<String>, primaryRoot: String? = primaryStorageRoot()): List<ImageEntry> {
        if (trashedPaths.isEmpty()) return images
        return images.filterNot { image ->
            val path = docIdToAbsolutePath(image.key.substringAfter('|'), primaryRoot)
            path != null && path in trashedPaths
        }
    }

    /**
     * Best-effort absolute path for a SAF document id such as "primary:DCIM/x.jpg";
     * [primaryRoot] is where the primary volume is, null when that is not known.
     */
    fun docIdToAbsolutePath(docId: String, primaryRoot: String? = primaryStorageRoot()): String? {
        val volume = docId.substringBefore(':')
        val relativePath = docId.substringAfter(':', "")
        return when (volume) {
            "primary" -> primaryRoot?.let { "$it/$relativePath" }
            else -> "/storage/$volume/$relativePath"
        }
    }

    private fun primaryStorageRoot(): String? = runCatching { Environment.getExternalStorageDirectory().absolutePath }.getOrNull()
}
