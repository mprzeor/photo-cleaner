package pl.przeor.photocleaner.timeline.io

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.Settings
import android.util.Log
import java.io.File
import kotlin.math.abs

/**
 * Sets a file's modification time to its capture time after the metadata has been written.
 *
 * Samsung Gallery (and some other apps) date videos by the file's modification time rather than
 * by the MP4 metadata, so a file whose date was just edited would otherwise show up "today".
 * The Storage Access Framework offers no way to set file times, so this needs a real path and
 * the "all files access" permission (API 30+) or WRITE_EXTERNAL_STORAGE (older devices).
 */
object FileTimes {
    private const val TAG = "FileTimes"
    private const val EXTERNAL_STORAGE_AUTHORITY = "com.android.externalstorage.documents"

    enum class Result { UPDATED, NO_PERMISSION, UNSUPPORTED_LOCATION, FAILED }

    fun hasAccess(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }

    /** Intents that open the system screen granting "all files access" (API 30+), most specific first. */
    fun accessSettingsIntents(context: Context): List<Intent> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return emptyList()
        return listOf(
            Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}")),
            Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),
        )
    }

    /** Filesystem path of a document served by the external-storage provider, or null for anything else. */
    fun pathFor(context: Context, documentUri: Uri): File? {
        if (documentUri.authority != EXTERNAL_STORAGE_AUTHORITY) return null
        val docId = runCatching { DocumentsContract.getDocumentId(documentUri) }.getOrNull() ?: return null
        val volume = docId.substringBefore(':')
        val relative = docId.substringAfter(':', "")
        val root: File = when (volume) {
            "primary" -> Environment.getExternalStorageDirectory()
            "home" -> Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS)
            else -> volumeDirectory(context, volume) ?: File("/storage/$volume")
        }
        return if (relative.isEmpty()) root else File(root, relative)
    }

    private fun volumeDirectory(context: Context, uuid: String): File? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val manager = context.getSystemService(StorageManager::class.java) ?: return null
        return manager.storageVolumes.firstOrNull { it.uuid.equals(uuid, ignoreCase = true) }?.directory
    }

    /**
     * Sets the modification time of [documentUri]'s file to [epochMillis] and asks the media scanner
     * to re-index it. Never throws: this runs after the date has gone into the file, and a failure
     * here must not make that write look failed – the user would be told so and lose the undo.
     */
    fun apply(context: Context, documentUri: Uri, mime: String, epochMillis: Long): Result = try {
        val file = pathFor(context, documentUri)
        when {
            file == null -> Result.UNSUPPORTED_LOCATION
            !hasAccess(context) -> Result.NO_PERMISSION
            !file.isFile -> Result.UNSUPPORTED_LOCATION
            else -> {
                val ok = setModified(file, epochMillis)
                if (!ok) Log.w(TAG, "The modification time of $file could not be set to $epochMillis")
                // The provider already scheduled a scan when our descriptor was closed; scan again so the
                // index sees the final modification time rather than the one from the write.
                runCatching { MediaScannerConnection.scanFile(context, arrayOf(file.absolutePath), arrayOf(mime), null) }
                    .onFailure { Log.w(TAG, "Cannot ask for a scan of $file", it) }
                if (ok) Result.UPDATED else Result.FAILED
            }
        }
    } catch (e: Exception) {
        Log.w(TAG, "Cannot set the file time of $documentUri", e)
        Result.FAILED
    }

    /**
     * The modification time [documentUri]'s file has now, or null when the app cannot tell: the
     * document has no path, or the app may not use it – the cases in which [apply] cannot set
     * the time either. Never throws: it is asked for on the way to a write, which goes ahead
     * without it.
     */
    fun modified(context: Context, documentUri: Uri): Long? = try {
        val file = pathFor(context, documentUri)
        if (file == null || !hasAccess(context)) null else modifiedOf(file)
    } catch (e: Exception) {
        Log.w(TAG, "Cannot read the file time of $documentUri", e)
        null
    }

    /** The modification time of [file]; null when it gives none – `lastModified` says 0 for a file that is not there or may not be read. */
    internal fun modifiedOf(file: File): Long? = try {
        file.lastModified().takeIf { it > 0L }
    } catch (e: Exception) {
        null
    }

    /**
     * True when [file] now has [epochMillis] as its modification time (file systems round it, some
     * to two seconds). False, never an exception, when the time cannot be set: the app may not, or
     * the time is one a file cannot have – `setLastModified` throws for a moment before 1970.
     */
    internal fun setModified(file: File, epochMillis: Long): Boolean = try {
        file.setLastModified(epochMillis) && abs(file.lastModified() - epochMillis) < 2_000L
    } catch (e: Exception) {
        false
    }
}
