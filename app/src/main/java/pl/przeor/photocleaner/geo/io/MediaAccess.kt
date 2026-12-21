package pl.przeor.photocleaner.geo.io

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.Log
import java.io.FileNotFoundException

/**
 * Opens media files for metadata reading in a way that avoids Android's location redaction.
 *
 * Since Android 10 the media provider strips GPS data from files handed to apps without
 * ACCESS_MEDIA_LOCATION, and since Android 12 read-only opens through the Storage Access
 * Framework are routed through the same provider. Three routes are tried in order:
 *  1. the MediaStore "original" URI (needs ACCESS_MEDIA_LOCATION; the documented way),
 *  2. a read/write SAF open, which the documents provider serves straight from the file,
 *  3. a plain read-only SAF open.
 */
object MediaAccess {
    private const val TAG = "MediaAccess"

    enum class Route(val label: String) {
        MEDIA_STORE_ORIGINAL("MediaStore (original)"),
        SAF_RW("SAF mode rw"),
        SAF_R("SAF mode r"),
    }

    class Opened(val pfd: ParcelFileDescriptor, val route: Route) : AutoCloseable {
        override fun close() = pfd.close()
    }

    /**
     * The providers of the phone's own storage. What they hand a caller that asks to read only
     * comes through the media provider, and that is the view with the position taken out.
     */
    private val HIDING_AUTHORITIES = setOf(
        "com.android.externalstorage.documents",
        "com.android.providers.media.documents",
        "com.android.providers.downloads.documents",
        "media",
    )

    /**
     * False when a file read through [route] may have had its position taken out on the way, so
     * that finding none says nothing about the file itself. That is the read-only open of a file
     * on the phone's own storage from Android 10 on. The original from the media store and a
     * read/write open show the file as it is stored, and so does a provider elsewhere (cloud
     * storage), which has nothing but read-only to offer. [authority] is that of the document;
     * one of another user of the phone has that user in front (`10@...`) and is the same provider.
     */
    fun showsPosition(route: Route, authority: String?, sdk: Int = Build.VERSION.SDK_INT): Boolean =
        route != Route.SAF_R || sdk < Build.VERSION_CODES.Q || authority?.substringAfterLast('@') !in HIDING_AUTHORITIES

    fun hasMediaLocationPermission(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
            context.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** Runtime permissions worth requesting on this Android version (empty when nothing is needed). */
    fun permissionsToRequest(context: Context): List<String> {
        if (hasMediaLocationPermission(context)) return emptyList()
        val wanted = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> listOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.ACCESS_MEDIA_LOCATION,
            )
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> listOf(
                Manifest.permission.READ_EXTERNAL_STORAGE,
                Manifest.permission.ACCESS_MEDIA_LOCATION,
            )
            else -> emptyList()
        }
        return wanted.filter { context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
    }

    /** Opens [uri] for reading using the first route that works. */
    fun openForRead(context: Context, uri: Uri): Opened {
        for (route in Route.values()) {
            try {
                openVia(context, uri, route)?.let { return Opened(it, route) }
            } catch (e: Exception) {
                if (route == Route.SAF_R) throw e
                Log.d(TAG, "${route.label} failed for $uri: $e")
            }
        }
        throw FileNotFoundException("Cannot open: $uri")
    }

    /** Opens [uri] through one specific route; null when the route is not applicable on this device. */
    fun openVia(context: Context, uri: Uri, route: Route): ParcelFileDescriptor? {
        val resolver = context.contentResolver
        return when (route) {
            Route.MEDIA_STORE_ORIGINAL -> {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || !hasMediaLocationPermission(context)) return null
                val mediaUri = MediaStore.getMediaUri(context, uri) ?: return null
                resolver.openFileDescriptor(MediaStore.setRequireOriginal(mediaUri), "r")
            }
            Route.SAF_RW -> resolver.openFileDescriptor(uri, "rw")
            Route.SAF_R -> resolver.openFileDescriptor(uri, "r")
        }
    }
}
