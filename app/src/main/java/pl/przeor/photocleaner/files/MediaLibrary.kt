package pl.przeor.photocleaner.files

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.util.Log
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The phone's media library: where Gallery gets its photos from, and where the system Trash is. */
object MediaLibrary {
    /**
     * The library's address of [file], or null when it has nothing at exactly that path. Throws
     * when it gives no answer, which says nothing about the file.
     */
    fun uriOf(resolver: ContentResolver, file: File): Uri? {
        val volume = MediaStore.VOLUME_EXTERNAL
        val collection = if (MediaTypes.isVideo(file.name)) MediaStore.Video.Media.getContentUri(volume) else MediaStore.Images.Media.getContentUri(volume)
        val found = resolver.query(collection, arrayOf(MediaStore.MediaColumns._ID), "${MediaStore.MediaColumns.DATA}=?", arrayOf(file.path), null)
            ?: throw IOException("the media library did not answer, try again")
        return found.use { c -> if (c.moveToFirst()) ContentUris.withAppendedId(collection, c.getLong(0)) else null }
    }

    /** Whether the item at [mediaUri] is in the Trash now; null when that cannot be told. */
    fun isTrashed(resolver: ContentResolver, mediaUri: Uri): Boolean? {
        val args = Bundle().apply { putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE) }
        return runCatching {
            resolver.query(mediaUri, arrayOf(MediaStore.MediaColumns.IS_TRASHED), args, null)
                ?.use { c -> if (c.moveToFirst()) c.getInt(0) == 1 else null }
        }.getOrNull()
    }

    /** Has the library read [file] again, and waits for that. Never throws. */
    fun update(context: Context, file: File) {
        try {
            val done = CountDownLatch(1)
            MediaScannerConnection.scanFile(context, arrayOf(file.path), null) { _, _ -> done.countDown() }
            if (!done.await(5, TimeUnit.SECONDS)) Log.w("MediaLibrary", "No answer about $file")
        } catch (e: Exception) {
            Log.w("MediaLibrary", "Cannot ask for $file to be read again", e)
        }
    }
}
