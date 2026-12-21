package pl.przeor.photocleaner.geo.scan

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import pl.przeor.photocleaner.geo.io.MediaAccess
import pl.przeor.photocleaner.geo.io.SafOps
import pl.przeor.photocleaner.geo.meta.MetadataReader
import pl.przeor.photocleaner.geo.meta.releaseQuietly
import java.util.Locale

/** Reads a few files from the folder through every access route and reports what each one sees. */
class GpsDiagnostics(private val context: Context) {

    private val probeTags = listOf(
        ExifInterface.TAG_GPS_LATITUDE,
        ExifInterface.TAG_GPS_LONGITUDE,
        ExifInterface.TAG_GPS_LATITUDE_REF,
        ExifInterface.TAG_GPS_LONGITUDE_REF,
        ExifInterface.TAG_GPS_ALTITUDE,
        ExifInterface.TAG_GPS_TIMESTAMP,
        ExifInterface.TAG_GPS_DATESTAMP,
    )

    suspend fun run(treeUri: Uri): String = withContext(Dispatchers.IO) {
        val media = SafOps.listTree(context.contentResolver, treeUri) { ensureActive() }.files
            .filter { MediaTypes.isMedia(it.item.name, it.item.mime) }
            .sortedWith(compareBy({ it.folder.lowercase(Locale.ROOT) }, { it.item.name.lowercase(Locale.ROOT) }))

        val samples = media.filter { !MediaTypes.isVideo(it.item.name, it.item.mime) }.take(3) +
            media.filter { MediaTypes.isVideo(it.item.name, it.item.mime) }.take(2)

        buildString {
            appendLine("${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine(
                "ACCESS_MEDIA_LOCATION: " +
                    if (MediaAccess.hasMediaLocationPermission(context)) "granted" else "MISSING (grant it in the app settings)",
            )
            appendLine("Selected folder with subfolders: ${media.size} media files")
            if (samples.isEmpty()) appendLine("No files to check.")
            for (found in samples) {
                val child = found.item
                appendLine()
                appendLine("${found.path { it.name }} (${child.mime.ifBlank { "?" }})")
                val isVideo = MediaTypes.isVideo(child.name, child.mime)
                for (route in MediaAccess.Route.values()) {
                    appendLine("  ${route.label}: ${probe(child.uri, isVideo, route)}")
                }
            }
        }.trimEnd()
    }

    private fun probe(uri: Uri, isVideo: Boolean, route: MediaAccess.Route): String = try {
        val pfd = MediaAccess.openVia(context, uri, route)
        if (pfd == null) {
            "skipped (not available on this device, or the permission is missing)"
        } else {
            pfd.use { if (isVideo) probeVideo(it.fileDescriptor) else probeImage(it.fileDescriptor) }
        }
    } catch (e: Exception) {
        "error ${e.javaClass.simpleName}: ${e.message}"
    }

    private fun probeImage(fd: java.io.FileDescriptor): String {
        val exif = ExifInterface(fd)
        val gps = MetadataReader.readGps(exif)
        val present = probeTags.filter { exif.hasAttribute(it) }
        val date = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL) ?: "none"
        return when {
            gps == null -> "no GPS (GPS tags in EXIF: ${if (present.isEmpty()) "none" else present.joinToString()}); DateTimeOriginal $date"
            gps.isZero -> "GPS 0, 0 (treated as missing); DateTimeOriginal $date"
            else -> "GPS ${gps.format()}; DateTimeOriginal $date"
        }
    }

    private fun probeVideo(fd: java.io.FileDescriptor): String {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(fd)
            val location = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION)
            val date = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE) ?: "none"
            if (location != null) "location '$location'; date $date" else "no location; date $date"
        } finally {
            retriever.releaseQuietly()
        }
    }
}
