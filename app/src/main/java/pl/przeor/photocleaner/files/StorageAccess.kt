package pl.przeor.photocleaner.files

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Environment
import android.provider.Settings

/** What the app needs before any of its functions can work. It is asked for once, before the start screen. */
object StorageAccess {
    /** Without the last one Android takes the location out of the photos and videos the app reads. */
    val PERMISSIONS = arrayOf(
        Manifest.permission.READ_MEDIA_IMAGES,
        Manifest.permission.READ_MEDIA_VIDEO,
        Manifest.permission.ACCESS_MEDIA_LOCATION,
    )

    fun hasAllFiles(): Boolean = Environment.isExternalStorageManager()

    fun hasPermissions(context: Context): Boolean =
        PERMISSIONS.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    /** The system screen with the switch for access to all files. */
    fun allFilesSettings(context: Context) =
        Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}"))

    /** The system screen of this app, for permissions Android does not ask about any more. */
    fun appSettings(context: Context) =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
}
