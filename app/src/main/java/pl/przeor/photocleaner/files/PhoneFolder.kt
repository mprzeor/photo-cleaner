package pl.przeor.photocleaner.files

import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import java.io.File
import java.io.IOException

/** A file of a listing, and the folder it sits in: `""` for the listed folder itself, otherwise e.g. `Trip/Day 1`. */
class FoundFile(val file: File, val folder: String) {
    val path: String get() = if (folder.isEmpty()) file.name else "$folder/${file.name}"
}

class FolderListing(
    val files: List<FoundFile>,
    /** Subfolders that were listed. */
    val subfolders: Int,
    /** Subfolders that could not be listed and were left out. */
    val unreadable: Int,
)

/** Folders of the phone's storage: the one the user picks, what it is called on screen, and what is in it. */
object PhoneFolder {
    /**
     * The folder the system's picker gave as [tree]. Null when it is not addressed by its place in
     * the phone's storage, as one opened through the shortcut Downloads is not.
     */
    fun of(tree: Uri): File? =
        if (tree.authority != STORAGE) null else at(DocumentsContract.getTreeDocumentId(tree), Environment.getExternalStorageDirectory())

    /** `primary:DCIM/Camera` is `DCIM/Camera` in [storage]; `home:` is its folder Documents. */
    internal fun at(documentId: String, storage: File): File? {
        val path = documentId.substringAfter(':', "")
        return when (documentId.substringBefore(':')) {
            "primary" -> storage.resolve(path)
            "home" -> storage.resolve("Documents").resolve(path)
            else -> null
        }
    }

    /** The address of [folder] for the system's picker, to open there. */
    fun addressOf(folder: File): Uri =
        DocumentsContract.buildDocumentUri(STORAGE, "primary:" + folder.relativeTo(Environment.getExternalStorageDirectory()).path)

    /** `Internal storage/DCIM/Camera` */
    fun label(folder: File, storage: File = Environment.getExternalStorageDirectory()): String =
        "Internal storage/${folder.relativeToOrSelf(storage).path}".removeSuffix("/")

    /**
     * The files in [folder] and, with [subfolders], in all folders below it. What has a name that
     * begins with a dot is left out: folders such as `.thumbnails`, and photos in the system
     * Trash, which stay where they were as `.trashed-…`. Throws when [folder] itself cannot be
     * listed. [checkActive] runs before each folder and stops the listing by throwing.
     */
    fun list(folder: File, subfolders: Boolean = true, checkActive: () -> Unit = {}): FolderListing {
        val files = ArrayList<FoundFile>()
        val waiting = ArrayDeque(listOf(folder to ""))
        var listed = -1 // the picked folder is not counted
        var unreadable = 0
        while (waiting.isNotEmpty()) {
            checkActive()
            val (current, path) = waiting.removeFirst()
            val entries = current.listFiles()
            if (entries == null) {
                if (current == folder) throw IOException("The folder ${folder.name} cannot be read")
                unreadable++
                continue
            }
            listed++
            for (entry in entries.sortedBy { it.name }) {
                when {
                    entry.name.startsWith(".") -> Unit
                    !entry.isDirectory -> files += FoundFile(entry, path)
                    subfolders -> waiting += entry to if (path.isEmpty()) entry.name else "$path/${entry.name}"
                }
            }
        }
        return FolderListing(files, listed, unreadable)
    }

    class NameTakenException(name: String) : IOException("This folder already has a file named $name")

    /** Gives [file] the name [newName] and returns it as it is then. A file that has that name already is not overwritten. */
    fun rename(file: File, newName: String): File {
        val renamed = File(file.parentFile, newName)
        if (renamed.exists()) throw NameTakenException(newName)
        if (!file.renameTo(renamed)) throw IOException("The storage did not rename the file")
        return renamed
    }

    private const val STORAGE = "com.android.externalstorage.documents"
}
