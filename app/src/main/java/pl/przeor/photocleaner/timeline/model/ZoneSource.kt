package pl.przeor.photocleaner.timeline.model

/** Where the time zone a date is shown in (or written with) comes from. */
enum class ZoneSource {
    /** The file's own EXIF `OffsetTimeOriginal` / QuickTime creation-date offset. */
    FILE,
    /** Copied from the file the dragged one was dropped next to. */
    NEIGHBOUR,
    /** Borrowed from the nearest photo in time, because the video carries no zone of its own. */
    INFERRED,
    /** The device's current time zone (nothing better is known). */
    DEVICE,
}
