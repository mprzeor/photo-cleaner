package pl.przeor.photocleaner.ui.common

import android.net.Uri
import android.provider.DocumentsContract
import java.text.DateFormat
import java.util.Date
import java.util.Locale

fun formatBytes(bytes: Long): String {
    val kb = 1024.0
    val mb = kb * 1024
    val gb = mb * 1024
    return when {
        bytes >= gb -> String.format(Locale.getDefault(), "%.2f GB", bytes / gb)
        bytes >= mb -> String.format(Locale.getDefault(), "%.1f MB", bytes / mb)
        bytes >= kb -> String.format(Locale.getDefault(), "%.0f KB", bytes / kb)
        else -> "$bytes B"
    }
}

fun formatDateTime(millis: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(millis))

fun formatDuration(ms: Long): String = when {
    ms < 1_000 -> "$ms ms"
    ms < 60_000 -> String.format(Locale.getDefault(), "%.1f s", ms / 1000.0)
    else -> "${ms / 60_000} min ${(ms % 60_000) / 1000} s"
}

/**
 * What a duplicate scan says about the subfolders it could not list, or null when it listed
 * every one: photos in them were not compared with anything, so a result without this note
 * would pass for the whole folder.
 */
fun unreadableFoldersNote(count: Int): String? = when {
    count <= 0 -> null
    count == 1 -> "1 subfolder could not be read, so its photos are not in this scan."
    else -> "$count subfolders could not be read, so their photos are not in this scan."
}

/** Turns a SAF tree URI such as `primary:DCIM/Camera` into "DCIM/Camera". */
fun folderLabel(uri: Uri): String = runCatching {
    val id = DocumentsContract.getTreeDocumentId(uri)
    val volume = id.substringBefore(':')
    val path = id.substringAfter(':', "")
    when {
        path.isBlank() -> if (volume == "primary") "Internal storage" else volume
        volume == "primary" -> path
        else -> "$volume/$path"
    }
}.getOrDefault(uri.toString())
