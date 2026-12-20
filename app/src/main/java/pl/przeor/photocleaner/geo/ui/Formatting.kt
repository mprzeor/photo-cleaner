package pl.przeor.photocleaner.geo.ui

import pl.przeor.photocleaner.geo.meta.Mp4GpsWriter
import pl.przeor.photocleaner.geo.model.DateSource
import pl.przeor.photocleaner.geo.model.GpsData
import pl.przeor.photocleaner.geo.model.MediaFile
import pl.przeor.photocleaner.geo.scan.CandidateFinder
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

private val DATE_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

fun formatDate(millis: Long): String = DATE_FORMAT.format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()))

fun formatTakenAt(file: MediaFile): String {
    val millis = file.takenAt ?: return "no date"
    return when (file.takenAtSource) {
        DateSource.METADATA -> formatDate(millis)
        DateSource.FILE_NAME -> "${formatDate(millis)} (from the file name only)"
        DateSource.NONE -> "no date"
    }
}

/**
 * Folder of a file relative to the picked one, for display: `main folder` for the picked folder
 * itself, the path for one or two levels, and the last two levels of anything deeper.
 */
fun formatFolder(folder: String): String {
    if (folder.isEmpty()) return "main folder"
    val parts = folder.split('/')
    return if (parts.size <= 2) folder else "…/" + parts.takeLast(2).joinToString("/")
}

/**
 * The position a write of [gps] leaves in a file: [gps] itself in a photo, what a video can hold
 * of it in a video (see [Mp4GpsWriter.stored]). Null when a video cannot hold it at all.
 */
fun positionAsStored(isVideo: Boolean, gps: GpsData): GpsData? =
    if (!isVideo) {
        gps
    } else {
        try {
            Mp4GpsWriter.stored(gps)
        } catch (e: IOException) {
            null
        }
    }

/** What the review says under the proposals about the write a Match would make. */
fun formatWillWrite(targetName: String, targetIsVideo: Boolean, gps: GpsData?): String {
    if (gps == null) return "The selected proposal has no GPS position – choose another one"
    val stored = positionAsStored(targetIsVideo, gps)
        ?: return "A video keeps four decimal places, and this position would be stored as 0, 0 – \"no position\". Choose another proposal or set it on the map"
    val asStored = if (targetIsVideo) " (as a video stores it: four decimal places, no altitude)" else ""
    return "Match writes only the GPS position to $targetName: ${stored.format()}$asStored. The file's date is not changed."
}

fun formatGps(file: MediaFile): String = when {
    file.gps != null -> file.gps.format()
    file.gpsZero -> "0, 0 (invalid)"
    else -> "none"
}

fun formatSize(bytes: Long): String = when {
    bytes >= 1L shl 30 -> String.format(Locale.US, "%.2f GB", bytes / (1L shl 30).toDouble())
    bytes >= 1L shl 20 -> String.format(Locale.US, "%.1f MB", bytes / (1L shl 20).toDouble())
    bytes >= 1L shl 10 -> String.format(Locale.US, "%.0f kB", bytes / 1024.0)
    else -> "$bytes B"
}

/** Difference `B - A` of capture times as text, e.g. `12 s later`, `3 min 5 s earlier`. */
fun formatTimeDelta(deltaMs: Long): String {
    val seconds = kotlin.math.abs(deltaMs) / 1000
    val magnitude = when {
        seconds < 60 -> "$seconds s"
        seconds < 3600 -> "${seconds / 60} min ${seconds % 60} s"
        seconds < 86_400 -> "${seconds / 3600} h ${(seconds % 3600) / 60} min"
        else -> "${seconds / 86_400} d ${(seconds % 86_400) / 3600} h"
    }
    return when {
        deltaMs == 0L -> "same time"
        deltaMs > 0 -> "$magnitude later"
        else -> "$magnitude earlier"
    }
}

/** Visual similarity 0..1 as a percentage, e.g. `72%`. */
fun formatSimilarity(score: Float): String = "${(score * 100).roundToInt()}%"

fun kindLabel(kind: CandidateFinder.Kind): String = when (kind) {
    CandidateFinder.Kind.NAME -> "similar name"
    CandidateFinder.Kind.TIME -> "time ±30 s"
    CandidateFinder.Kind.VISUAL -> "similar look"
    CandidateFinder.Kind.NEAREST -> "nearest in time"
}
