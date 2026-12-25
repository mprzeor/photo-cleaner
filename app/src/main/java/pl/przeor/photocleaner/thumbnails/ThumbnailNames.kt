package pl.przeor.photocleaner.thumbnails

import pl.przeor.photocleaner.timeline.scan.MediaTypes
import kotlin.math.roundToInt

/** Which files get a thumbnail, what it is called, where it goes and how big it is. */
object ThumbnailNames {
    const val MAX_SIDE = 2048
    private val YEAR = Regex("^(19|20)[0-9]{2}")

    /** Raw files are left out: the phone saves a JPEG of the same name beside each. */
    private val RAW = setOf("dng", "cr2", "cr3", "nef", "arw", "raf", "orf", "rw2", "pef")

    /** The folder for the thumbnails of [folder], in the phone's storage; null when its name does not begin with a year. */
    fun targetOf(folder: String): String? = YEAR.find(folder)?.let { "Photos/${it.value}/$folder" }

    /** `a_lr.jpg` gives `a_lr_thumb.jpg`. */
    fun thumbOf(name: String): String = name.substringBeforeLast('.') + "_thumb.jpg"

    fun isRaw(name: String): Boolean = MediaTypes.extension(name) in RAW

    /** The size with the same proportions whose longer side is at most [MAX_SIDE]; a small photo is not enlarged. */
    fun fit(width: Int, height: Int): Pair<Int, Int> {
        val scale = minOf(1.0, MAX_SIDE.toDouble() / maxOf(width, height))
        return maxOf(1, (width * scale).roundToInt()) to maxOf(1, (height * scale).roundToInt())
    }
}
