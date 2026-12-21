package pl.przeor.photocleaner.geo.model

import java.util.Locale

/** Geographic position read from a photo (EXIF) or a video (ISO 6709 string in the MP4 'udta' atom). */
data class GpsData(
    val latitude: Double,
    val longitude: Double,
    val altitude: Double? = null,
) {
    /** `0, 0` is what many exporters write when the position is unknown; it is treated as "no GPS". */
    val isZero: Boolean get() = latitude == 0.0 && longitude == 0.0

    fun format(): String {
        val base = String.format(Locale.US, "%.5f, %.5f", latitude, longitude)
        return if (altitude != null) base + String.format(Locale.US, " (%.0f m a.s.l.)", altitude) else base
    }
}
