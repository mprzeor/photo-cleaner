package pl.przeor.photocleaner.di

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Log
import androidx.annotation.RequiresApi
import pl.przeor.photocleaner.geo.scan.MediaTypes
import pl.przeor.photocleaner.timeline.io.ContentDigest
import pl.przeor.photocleaner.timeline.io.SafOps
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Where the app puts a copy of a photo or video that it holds and can no longer put where it
 * belongs: the file it was for is gone, or has been replaced by another, or the record saying
 * which file it was for is damaged. Timeline and Geo both use it.
 *
 * Such a copy may be the only whole one there is, so it has to end up where its owner finds it
 * and where it outlives the app. On Android 10 and later that is a folder of the shared storage:
 * `Pictures/PhotoCleaner recovered` for a photo, `Movies/PhotoCleaner recovered` for a video and
 * `Download/PhotoCleaner recovered` for anything else – it shows in the gallery and in every file
 * manager, and stays when the app is removed. The app's own folder under `Android/data` is none
 * of that there: other apps, file managers included, are kept out of it, and it goes with the
 * app. It is used on Android 9 and earlier, where it can be browsed and the shared folders would
 * take a permission, and as the place of last resort on later versions. There it is left out of
 * the backups Android makes of the app (`res/xml/backup_rules.xml`, `data_extraction_rules.xml`):
 * the safety copies are kept out of them on purpose, and what is rescued from them is the same
 * photos.
 *
 * A copy that had to go to the place of last resort on Android 10 or later is not left at that:
 * every start of the app tries the shared storage for it again ([publishWaiting]), and the start
 * screen offers to save what is still there into a folder the user picks ([exportTo]).
 */
object RecoveredFiles {
    private const val TAG = "RecoveredFiles"

    /** The app's own folder on shared storage. The backup rules name it too. */
    private const val DIR = "recovered"

    /** The folder the copies get under `Pictures`, `Movies` or `Download`. */
    internal const val ALBUM = "PhotoCleaner recovered"

    /** The part of the shared storage a copy belongs to, by what it is. */
    internal enum class Shelf(val folder: String) {
        PICTURES("Pictures"),
        MOVIES("Movies"),
        DOWNLOADS("Download"),
    }

    /**
     * Copies [data] to where the user finds it, under [name]; returns where it is, or null when
     * it could not be put anywhere. On Android 10 and later the result names the place as the
     * user sees it (`Pictures/PhotoCleaner recovered/IMG_1.jpg`) and is not a path to open.
     */
    @Synchronized // a copy that is still being written must not be taken for one that waits to be moved
    fun keep(context: Context, name: String, data: File): File? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            keepInSharedStorage(context.contentResolver, name, data)?.let { return it }
        }
        val dir = context.getExternalFilesDir(DIR) ?: return null
        return keep(dir, name, data)
    }

    /** As above, into [dir]. A copy already there under that name is not overwritten: the new one gets a number in front. */
    internal fun keep(dir: File, name: String, data: File): File? {
        val safeName = plainName(name)
        var out = File(dir, safeName)
        var n = 1
        while (out.exists()) out = File(dir, "${n++}_$safeName")
        return try {
            data.copyTo(out)
            out
        } catch (e: IOException) {
            out.delete()
            null
        }
    }

    /**
     * The copies that are still in the app's own folder although they belong in the shared
     * storage: the media store would not take them when they were made. Empty on Android 9 and
     * earlier, where that folder is their place.
     */
    fun waiting(context: Context): List<File> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return emptyList()
        return waitingIn(context.getExternalFilesDir(DIR) ?: return emptyList())
    }

    internal fun waitingIn(dir: File): List<File> = dir.listFiles()?.filter { it.isFile }?.sortedBy { it.name }.orEmpty()

    /**
     * Tries the shared storage once more for every copy that is still in the app's own folder;
     * one that got there is removed from here. Returns how many stay. Called at the start of the
     * app: whatever made the media store refuse may have passed.
     */
    @Synchronized
    fun publishWaiting(context: Context): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return 0
        val resolver = context.contentResolver
        return moveEach(waiting(context)) { keepInSharedStorage(resolver, it.name, it) != null }
    }

    /** What [exportTo] did: [saved] copies are in the folder now, [left] stay in the app. */
    class Exported(val saved: Int, val left: Int)

    /**
     * Copies what is still in the app's own folder into [tree], a folder the user picked, and
     * removes from here each copy that reads back from there as it was written.
     */
    @Synchronized
    fun exportTo(context: Context, tree: Uri): Exported {
        val files = waiting(context)
        val resolver = context.contentResolver
        val folder = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val left = moveEach(files) { copyInto(resolver, folder, it) }
        return Exported(files.size - left, left)
    }

    /**
     * Hands each of [files] to [put], which says whether the copy it made elsewhere is whole;
     * only then is the file removed. A [put] that fails counts as one that made no copy. Returns
     * how many files stay.
     */
    internal fun moveEach(files: List<File>, put: (File) -> Boolean): Int {
        var left = 0
        for (file in files) {
            val moved = try {
                put(file)
            } catch (e: Exception) {
                false
            }
            if (!moved || (!file.delete() && file.exists())) left++
        }
        return left
    }

    /** Makes a document of [file] in [folder]; true when it reads back as [file]. Nothing half-made is left. */
    private fun copyInto(resolver: ContentResolver, folder: Uri, file: File): Boolean {
        var created: Uri? = null
        try {
            val document = DocumentsContract.createDocument(resolver, folder, shelfFor(file.name).second, file.name) ?: return false
            created = document
            (resolver.openFileDescriptor(document, "w") ?: throw IOException("Cannot open the copy for writing")).use { descriptor ->
                FileOutputStream(descriptor.fileDescriptor).use { out ->
                    file.inputStream().use { it.copyTo(out) }
                    out.flush()
                    try {
                        out.fd.sync()
                    } catch (_: IOException) {
                        // A provider that streams the document has nothing to sync; reading it back decides.
                    }
                }
            }
            // Read back the way the bytes are stored: a folder on the phone's own storage may hand a
            // read-only reader the photo with its position blanked, and that would never match a
            // copy that has one – the copy just made would be deleted, and so every time.
            val written = SafOps.digestOfStream(resolver, document)
            if (!written.contentEquals(ContentDigest.of(file))) throw IOException("The copy does not read back as it was written")
            return true
        } catch (e: Exception) {
            Log.w(TAG, "Cannot save ${file.name} to the picked folder", e)
            try {
                created?.let { DocumentsContract.deleteDocument(resolver, it) }
            } catch (_: Exception) {
                // What is left of it is in a folder the user picked, where they can see and remove it.
            }
            return false
        }
    }

    /** [name] as the name of one file: nothing in it leads to another folder. */
    internal fun plainName(name: String): String = name.replace('/', '_').ifBlank { "photo" }

    /** The MIME type a copy called [name] is stored under, and the shelf that takes that type. */
    internal fun shelfFor(name: String): Pair<Shelf, String> {
        val mime = MediaTypes.effectiveMime(name, null)
        return when {
            mime.startsWith("image/") -> Shelf.PICTURES to mime
            mime.startsWith("video/") -> Shelf.MOVIES to mime
            // The collections of pictures and videos take nothing else; the downloads take anything.
            else -> Shelf.DOWNLOADS to "application/octet-stream"
        }
    }

    /**
     * Hands [data] to the media store, which needs no permission for a file the app adds itself
     * and gives the copy a name of its own when one of that name is already there. The copy
     * counts only once it reads back as [data] and has become visible: whoever asked for it
     * deletes [data] afterwards. Null when it could not be made; nothing half-made is left.
     */
    @RequiresApi(Build.VERSION_CODES.Q)
    private fun keepInSharedStorage(resolver: ContentResolver, name: String, data: File): File? {
        val safeName = plainName(name)
        val (shelf, mime) = shelfFor(safeName)
        val folder = "${shelf.folder}/$ALBUM"
        var row: Uri? = null
        try {
            val volume = MediaStore.VOLUME_EXTERNAL_PRIMARY
            val collection = when (shelf) {
                Shelf.PICTURES -> MediaStore.Images.Media.getContentUri(volume)
                Shelf.MOVIES -> MediaStore.Video.Media.getContentUri(volume)
                Shelf.DOWNLOADS -> MediaStore.Downloads.getContentUri(volume)
            }
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, safeName)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
                put(MediaStore.MediaColumns.IS_PENDING, 1) // not shown to anybody until it is whole
            }
            val inserted = resolver.insert(collection, values) ?: return null
            row = inserted
            (resolver.openFileDescriptor(inserted, "w") ?: throw IOException("Cannot open the copy for writing")).use { descriptor ->
                FileOutputStream(descriptor.fileDescriptor).use { out ->
                    data.inputStream().use { it.copyTo(out) }
                    out.fd.sync()
                }
            }
            val written = (resolver.openInputStream(inserted) ?: throw IOException("Cannot read the copy back")).use { ContentDigest.of(it) }
            if (!written.contentEquals(ContentDigest.of(data))) throw IOException("The copy does not read back as it was written")
            val updated = resolver.update(inserted, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            val shown = rowOf(resolver, inserted)
            if (!isPublished(updated, shown?.pending)) throw IOException("The copy could not be made visible")
            return File(folder, shown?.name ?: safeName)
        } catch (e: Exception) {
            Log.w(TAG, "Cannot keep $safeName in $folder", e)
            try {
                row?.let { resolver.delete(it, null, null) }
            } catch (_: Exception) {
                // What is left of it stays pending, and the media store clears that away itself.
            }
            return null
        }
    }

    /**
     * True when the copy has become visible. Making it so can change no row without failing, and
     * a copy that stays pending is shown to nobody and cleared away by the media store after a
     * while, so the answer of that update counts ([rowsUpdated]), and so does the row when it
     * says that it is still pending ([stillPending]; null when it does not answer).
     */
    internal fun isPublished(rowsUpdated: Int, stillPending: Boolean?): Boolean = rowsUpdated > 0 && stillPending != true

    /** What the media store says of a copy: [name] is the one asked for, or that with a number when it was taken. */
    private class Row(val name: String?, val pending: Boolean)

    private fun rowOf(resolver: ContentResolver, row: Uri): Row? =
        runCatching {
            resolver.query(row, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.IS_PENDING), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) Row(cursor.getString(0), cursor.getInt(1) != 0) else null
            }
        }.getOrNull()
}
