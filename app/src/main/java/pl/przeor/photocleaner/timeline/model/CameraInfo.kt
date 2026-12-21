package pl.przeor.photocleaner.timeline.model

/**
 * Samsung-only structures found in a video. Only the ones Samsung Camera writes prove that a Galaxy
 * recorded the file: Samsung Gallery's editor adds SEF data to any video it saves, whoever shot it.
 */
enum class SamsungMarker(val tag: String, val fromCamera: Boolean) {
    /** `moov/udta/smta`, written by Samsung Camera; its `mdln` child carries the model (e.g. `SM-S918B`). */
    SMTA("smta", true),
    /** `moov/udta/@sec`, written by older Samsung cameras; starts with make and model strings. */
    SEC("@sec", true),
    /** A `sefd` atom (Samsung Extended Format data) at the top level or inside `udta`. */
    SEFD("sefd", false),
    /** Raw SEF data after the last atom, ending in `SEFT`. */
    SEF_TRAILER("SEF trailer", false),
}

/** What the metadata proves about the device that captured a file. */
enum class CameraVerdict {
    /** A Samsung Galaxy: named as maker / model, or Samsung Camera data is present. */
    SAMSUNG,
    /** Another maker or model is named. */
    OTHER,
    /** No maker or model at all, so the file cannot be shown to come from a Samsung Galaxy. */
    UNKNOWN,
}

/** Maker, model and vendor-specific evidence read from a photo (EXIF) or a video (MP4 atoms). */
data class CameraInfo(
    val make: String? = null,
    val model: String? = null,
    /** Marketing name such as "Galaxy S23 Ultra" (Samsung stores it in the QuickTime `auth` atom). */
    val marketingName: String? = null,
    /** EXIF `Software`, QuickTime software, or the iTunes encoder tag. */
    val software: String? = null,
    /** Android release of the recording app (`com.android.version`); every Android recording has it. */
    val androidVersion: String? = null,
    val samsungMarkers: Set<SamsungMarker> = emptySet(),
) {
    /** Maker, model or marketing name says Samsung / Galaxy. */
    val namedSamsung: Boolean
        get() = make?.contains("samsung", ignoreCase = true) == true || looksLikeGalaxy(model) || looksLikeGalaxy(marketingName)

    val hasSamsungCameraData: Boolean get() = samsungMarkers.any { it.fromCamera }

    /** Samsung data that only shows the file passed through Samsung software, with nothing from Samsung Camera. */
    val hasOnlySamsungEditData: Boolean get() = samsungMarkers.isNotEmpty() && !hasSamsungCameraData

    val verdict: CameraVerdict
        get() = when {
            namedSamsung || hasSamsungCameraData -> CameraVerdict.SAMSUNG
            !make.isNullOrBlank() || !model.isNullOrBlank() -> CameraVerdict.OTHER
            else -> CameraVerdict.UNKNOWN
        }

    val isSamsungGalaxy: Boolean get() = verdict == CameraVerdict.SAMSUNG

    /** "Samsung Galaxy S23 Ultra (SM-S918B)", "Apple iPhone 15 Pro", "Canon EOS R5"; null when nothing is named. */
    val displayName: String?
        get() {
            val maker = make?.trim()?.takeIf { it.isNotEmpty() }?.let(::capitalised)
                ?: "Samsung".takeIf { namedSamsung }
            val code = model?.trim()?.takeIf { it.isNotEmpty() }
            val name = marketingName?.trim()?.takeIf { it.isNotEmpty() && !it.equals(code, ignoreCase = true) }
            val device = if (name != null && code != null) "$name ($code)" else name ?: code
            return when {
                device == null -> maker
                maker == null || device.startsWith(maker, ignoreCase = true) -> device
                else -> "$maker $device"
            }
        }

    companion object {
        val EMPTY = CameraInfo()

        fun looksLikeGalaxy(s: String?): Boolean {
            val t = s?.trim() ?: return false
            return t.startsWith("SM-", ignoreCase = true) || t.contains("galaxy", ignoreCase = true) ||
                t.contains("samsung", ignoreCase = true)
        }

        /** "samsung" → "Samsung"; names that already contain capitals are left alone. */
        private fun capitalised(s: String): String =
            if (s.none { it.isUpperCase() }) s.replaceFirstChar { it.uppercase() } else s
    }
}
