package pl.przeor.photocleaner.timeline.model

import pl.przeor.photocleaner.timeline.scan.MediaTypes
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The names the camera of a Samsung Galaxy gives its files: the local time of the shot, `20260131_142530.jpg`.
 * The user adds `_lr` to the name of a photo edited in Lightroom, `20260131_142530_lr.jpg`.
 */
object CameraFileName {
    private const val EDITED = "_lr"
    private val FORM = Regex("[0-9]{8}_[0-9]{6}($EDITED)?\\.(?!jpeg$|jpe$)[a-z0-9]+", RegexOption.IGNORE_CASE)
    private val TIME = DateTimeFormatter.ofPattern("uuuuMMdd_HHmmss", Locale.ROOT)

    fun matches(name: String): Boolean = FORM.matches(name)

    /** Such a name for the file [name] taken at [takenAt]. It keeps `_lr` and its extension: a new name does not turn a video into a JPEG. */
    fun of(takenAt: Long, zone: ZoneId, name: String): String {
        val extension = MediaTypes.extension(name).let { if (it == "jpeg" || it == "jpe") "jpg" else it }
        val edited = if (name.substringBeforeLast('.').endsWith(EDITED, ignoreCase = true)) EDITED else ""
        return TIME.format(Instant.ofEpochMilli(takenAt).atZone(zone)) + edited + "." + extension
    }
}
