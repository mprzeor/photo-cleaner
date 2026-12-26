package pl.przeor.photocleaner.files

import android.content.ContentResolver
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.core.net.toFile
import java.io.FileNotFoundException

/** The file a `file://` address is of; null for any other address. */
fun Uri.fileOrNull() = if (scheme == ContentResolver.SCHEME_FILE) toFile() else null

/**
 * [ContentResolver.openFileDescriptor] for the write code of Geo and Timeline, which still goes by
 * addresses. Opened to be written, a file that is not there would be made, empty; here that throws.
 */
fun ContentResolver.openExisting(uri: Uri, mode: String): ParcelFileDescriptor? {
    if (uri.fileOrNull()?.isFile == false) throw FileNotFoundException("$uri is not there")
    return openFileDescriptor(uri, mode)
}
