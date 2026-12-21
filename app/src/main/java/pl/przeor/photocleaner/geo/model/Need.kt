package pl.przeor.photocleaner.geo.model

/**
 * What a file is missing and can receive from a similar file. Only the position is ever copied:
 * the capture date is read (for matching by time and for display) but never written.
 */
enum class Need(val label: String) {
    GPS("GPS"),
}
