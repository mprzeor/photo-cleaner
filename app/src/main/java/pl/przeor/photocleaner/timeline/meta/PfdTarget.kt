package pl.przeor.photocleaner.timeline.meta

import android.os.ParcelFileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream

/**
 * Wraps a read/write ParcelFileDescriptor (from `ContentResolver.openFileDescriptor(uri, "rw")`)
 * as a [RandomAccessTarget]. Closing the target closes the descriptor.
 */
fun ParcelFileDescriptor.asRandomAccessTarget(): RandomAccessTarget {
    val input = FileInputStream(fileDescriptor)
    val output = FileOutputStream(fileDescriptor)
    // Streams built from a FileDescriptor do not own it on Android; the PFD itself is closed last.
    return ChannelTarget(input.channel, output.channel, listOf(output, input, this))
}

/** Read-only variant for a descriptor opened in "r" mode. Closing the target closes the descriptor. */
fun ParcelFileDescriptor.asReadOnlyTarget(): RandomAccessTarget {
    val input = FileInputStream(fileDescriptor)
    return ChannelTarget(input.channel, null, listOf(input, this))
}
