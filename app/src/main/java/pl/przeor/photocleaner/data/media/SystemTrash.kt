package pl.przeor.photocleaner.data.media

import android.content.ContentResolver
import android.content.ContentUris
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import java.io.IOException

/** Helpers around the system (MediaStore) Trash that gallery apps show as the bin. */
object SystemTrash {
    private const val EXTERNAL_STORAGE = "com.android.externalstorage.documents"

    /** The folder of the primary volume that the storage provider also offers as a root of its own, with ids that begin `home:`. */
    private const val DOCUMENTS = "Documents"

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
            val path = pathOf(image.key, primaryRoot)
            path != null && path in trashedPaths
        }
    }

    /**
     * The MediaStore item of the image with [key] – what the Trash is asked to take – or null
     * when the media library has no item at exactly that file's path. Nothing less will do for a
     * file that is about to be moved to the Trash. An item that merely has its name and size is,
     * among duplicates, most likely the copy in another folder. Null as well on a device that
     * predates the Trash (Android < 11).
     *
     * Throws when the media library gives no answer at all: that says nothing about the photo,
     * and must not be told to the user as a photo the library does not have.
     */
    fun mediaUriOf(resolver: ContentResolver, key: String): Uri? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val path = pathOf(key) ?: return null
        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val found = resolver.query(collection, arrayOf(MediaStore.MediaColumns._ID), "${MediaStore.MediaColumns.DATA}=?", arrayOf(path), null)
            ?: throw IOException("the media library did not answer, try again")
        return found.use { c -> if (c.moveToFirst()) ContentUris.withAppendedId(collection, c.getLong(0)) else null }
    }

    /**
     * Where on disk the file of the image with [key] is (`<authority>|<documentId>`, see
     * [ImageEntry.key]); null when that cannot be told. Only the document ids of the device's own
     * storage provider say where a file is: another provider's id may look the same and mean
     * something else.
     */
    fun pathOf(key: String, primaryRoot: String? = primaryStorageRoot()): String? {
        if (key.substringBefore('|', "") != EXTERNAL_STORAGE) return null
        return docIdToAbsolutePath(key.substringAfter('|'), primaryRoot)
    }

    /**
     * Best-effort absolute path for a SAF document id such as "primary:DCIM/x.jpg";
     * [primaryRoot] is where the primary volume is, null when that is not known. An id that
     * begins `home:` is of a file reached through the provider's Documents root, which is the
     * Documents folder of the primary volume and not a volume called "home".
     */
    fun docIdToAbsolutePath(docId: String, primaryRoot: String? = primaryStorageRoot()): String? {
        val volume = docId.substringBefore(':')
        val relativePath = docId.substringAfter(':', "")
        return when (volume) {
            "primary" -> primaryRoot?.let { "$it/$relativePath" }
            "home" -> primaryRoot?.let { "$it/$DOCUMENTS/$relativePath" }
            else -> "/storage/$volume/$relativePath"
        }
    }

    private fun primaryStorageRoot(): String? = runCatching { Environment.getExternalStorageDirectory().absolutePath }.getOrNull()
}
