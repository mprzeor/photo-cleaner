package pl.przeor.photocleaner.geo.model

import pl.przeor.photocleaner.geo.vision.VisualSignature

/** Minimal view of a file used by the matchers (keeps them free of Android types so they are unit-testable). */
interface MatchableFile {
    val name: String

    /** True when the file carries a usable (non-zero) position. */
    val hasGps: Boolean

    val isVideo: Boolean

    /** Capture time in epoch millis when it is known reliably (metadata or file name), otherwise null. */
    val captureTime: Long?

    /** How the picture (or a frame of the video) looks; null when no preview could be decoded. */
    val visual: VisualSignature? get() = null

    /**
     * False when nobody could find out whether the file has a position: its metadata did not
     * read. That is not a file without one. It is not offered for fixing – it may well have a
     * position, and a write would replace it – and it has none to give to another file.
     */
    val positionKnown: Boolean get() = true

    /** What this file lacks and a similar file can supply: the position, or nothing. */
    val needs: Set<Need>
        get() = if (hasGps || !positionKnown) emptySet() else setOf(Need.GPS)

    /** Whether this file can be the source for [need]. */
    fun provides(need: Need): Boolean = when (need) {
        Need.GPS -> hasGps
    }
}
