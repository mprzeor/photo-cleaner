package pl.przeor.photocleaner.geo.io

import java.util.concurrent.CancellationException

/**
 * Walks a folder tree and lists every file in it, subfolders included. Free of Android types so the
 * rules can be unit-tested: hidden folders (name starting with a dot, e.g. `.thumbnails`) are not
 * entered, a subfolder that cannot be listed is skipped rather than failing the whole walk, and no
 * folder is listed twice – nor is a file, which a provider may show in more than one folder.
 * Timeline's scanner walks its folder with this too.
 */
object TreeWalker {
    /** A file and the folder it sits in, relative to the root: `""` for the root itself, otherwise e.g. `Trip/Day 1`. */
    data class Found<T>(val item: T, val folder: String) {
        /** Path relative to the root, built with [name]. */
        fun path(name: (T) -> String): String = if (folder.isEmpty()) name(item) else "$folder/${name(item)}"
    }

    data class Listing<T>(
        val files: List<Found<T>>,
        /** Subfolders that were listed (the root is not counted). */
        val subfolders: Int,
        /** Subfolders that could not be listed and were left out. */
        val unreadable: Int,
    )

    /**
     * @param children lists one folder. A failure on [root] propagates; on a subfolder it only skips that subfolder.
     * @param key identifies a folder or a file, so that one reachable by two routes is listed once.
     * @param onFolder runs before each folder is listed, e.g. to honour cancellation.
     */
    fun <T> walk(
        root: T,
        children: (T) -> List<T>,
        isFolder: (T) -> Boolean,
        name: (T) -> String,
        key: (T) -> Any,
        onFolder: () -> Unit = {},
    ): Listing<T> {
        val files = ArrayList<Found<T>>()
        val seen = hashSetOf(key(root))
        val pending = ArrayDeque<Pair<T, String>>()
        var subfolders = 0
        var unreadable = 0

        fun collect(entries: List<T>, path: String) {
            for (entry in entries) {
                if (!isFolder(entry)) {
                    if (seen.add(key(entry))) files += Found(entry, path)
                    continue
                }
                val entryName = name(entry)
                if (isHidden(entryName) || !seen.add(key(entry))) continue
                pending += entry to if (path.isEmpty()) entryName else "$path/$entryName"
            }
        }

        onFolder()
        collect(children(root), "")
        while (pending.isNotEmpty()) {
            val (folder, path) = pending.removeFirst()
            onFolder()
            val entries = try {
                children(folder)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                unreadable++
                continue
            }
            subfolders++
            collect(entries, path)
        }
        return Listing(files, subfolders, unreadable)
    }

    fun isHidden(name: String): Boolean = name.isBlank() || name.startsWith(".")
}
