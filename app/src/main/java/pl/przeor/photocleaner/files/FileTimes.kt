package pl.przeor.photocleaner.files

import android.content.Context
import android.util.Log
import java.io.File
import kotlin.math.abs

/**
 * The modification time of a file. Samsung Gallery dates videos by it rather than by what is in
 * them, so after a write to a file it is set: to the new date by Timeline, back to what it was by Geo.
 */
object FileTimes {
    enum class Result { UPDATED, FAILED }

    /**
     * Sets the modification time of [file], which has just been written to, and has the media
     * library read it again. Never throws: what was to be written is in the file by now, and a
     * failure here must not make that write look failed.
     */
    fun apply(context: Context, file: File, epochMillis: Long): Result {
        // With the time of the write first: a file with the time and the size the library knows is
        // not read again, so a new position would not get to Gallery.
        MediaLibrary.update(context, file)
        val set = setModified(file, epochMillis)
        MediaLibrary.update(context, file)
        if (!set) Log.w("FileTimes", "The modification time of $file could not be set to $epochMillis")
        return if (set) Result.UPDATED else Result.FAILED
    }

    /** The modification time of [file]; null when it gives none – `lastModified` says 0 for a file that is not there. */
    fun modifiedOf(file: File): Long? = file.lastModified().takeIf { it > 0L }

    /**
     * True when [file] now has [epochMillis] as its modification time (file systems round it).
     * False, never an exception, when the time cannot be set: `setLastModified` throws for a
     * moment before 1970.
     */
    fun setModified(file: File, epochMillis: Long): Boolean = try {
        file.setLastModified(epochMillis) && abs(file.lastModified() - epochMillis) < 2_000L
    } catch (e: Exception) {
        false
    }
}
