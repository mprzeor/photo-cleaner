package pl.przeor.photocleaner.files

import android.content.Context
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/** Thrown when somebody else has written to a file meanwhile; it is then left as it is. */
class FileChangedException(name: String) : IOException("$name has been changed in the meantime, so it was left as it is")

/**
 * Changes the user's photos and videos, by putting a changed copy in the place of the file.
 *
 * The copy is made in the folder of the file and changed there. Once it is complete and on
 * storage it takes the name of the file, which is one step for the file system. The app may
 * be closed at any moment: the name always leads to a whole file, the old one or the new one.
 * What can be left behind is an unfinished copy under a hidden name, which goes with the next
 * write in that folder.
 *
 * The last write can be taken back until its function is left: the file as it was before is kept
 * in the folder [originals]. [finish] is what is done to a file once it is in its place (see
 * [FileTimes.apply]).
 */
class SafeWriter(private val originals: File, private val finish: (File, Long) -> FileTimes.Result) {

    constructor(context: Context) :
        this(File(context.noBackupFilesDir, "undo"), { file, modified -> FileTimes.apply(context, file, modified) })

    /** Tells whether somebody else has written to a file. */
    internal data class Stamp(val size: Long, val modified: Long) {
        constructor(file: File) : this(file.length(), file.lastModified())
    }

    /** A finished write, for [undo]. [fileTime] says whether the file has the modification time it was to have. */
    class Written internal constructor(
        internal val file: File,
        internal val original: File,
        internal val before: Stamp,
        internal val after: Stamp,
        val fileTime: FileTimes.Result,
    )

    private var last: Written? = null

    init {
        originals.deleteRecursively() // of an earlier run
    }

    /**
     * Has [change] change a copy of [file] and puts it in the place of [file], with the
     * modification time [modified], or the one [file] had. When anything goes wrong this throws,
     * [file] is what it was, and the write before this one can still be taken back.
     */
    fun write(file: File, modified: Long? = null, change: (copy: File) -> Unit): Written {
        val before = Stamp(file)
        val time = modified ?: before.modified
        File(file.parentFile, COPY).delete() // one left behind takes up room
        originals.mkdirs()
        val original = File.createTempFile("original", null, originals)
        try {
            file.copyTo(original, overwrite = true, BUFFER)
            replace(file, original, before, before.size, time, change)
        } catch (e: Throwable) {
            original.delete()
            throw e
        }
        forget() // the write before this one
        val after = Stamp(file) // now: [finish] takes a while, and another app may write to the file meanwhile
        val fileTime = finish(file, time)
        return Written(file, original, before, after, fileTime).also { last = it }
    }

    /** Whether [undo] can still take [written] back. */
    fun canUndo(written: Written): Boolean = written === last

    /**
     * Makes the file, byte for byte, what it was before [written], and says whether it has the
     * modification time of then. Throws [FileChangedException] when somebody else has written to it since.
     */
    fun undo(written: Written): FileTimes.Result {
        if (!canUndo(written)) throw IOException("only the last change can be undone")
        try {
            if (Stamp(written.file) != written.after) throw FileChangedException(written.file.name) // before a long copy
            replace(written.file, written.original, written.after, written.before.size, written.before.modified) {}
        } catch (e: FileChangedException) {
            forget()
            throw e
        }
        forget()
        return finish(written.file, written.before.modified)
    }

    /** Puts a copy of [original], which is [size] bytes long, in the place of [file], provided that it still is [expected]. */
    private fun replace(file: File, original: File, expected: Stamp, size: Long, modified: Long, change: (File) -> Unit) {
        val copy = File(file.parentFile, COPY)
        try {
            original.copyTo(copy, overwrite = true, BUFFER)
            if (copy.length() != size) throw IOException("${file.name} could not be copied")
            change(copy)
            RandomAccessFile(copy, "rw").use { it.fd.sync() }
            FileTimes.setModified(copy, modified) // already here: the app may be closed before [finish]
            if (Stamp(file) != expected) throw FileChangedException(file.name)
            if (!copy.renameTo(file)) throw IOException("The storage did not put the new ${file.name} in place")
        } finally {
            copy.delete()
        }
    }

    /** Drops what [undo] would need for [written]: it is not going to be taken back. */
    fun forget(written: Written) {
        if (canUndo(written)) forget()
    }

    private fun forget() {
        last?.original?.delete()
        last = null
    }

    internal companion object {
        const val COPY = ".photocleaner.tmp"
        private const val BUFFER = 1024 * 1024
    }
}
