package pl.przeor.photocleaner.geo.scan

import pl.przeor.photocleaner.geo.model.MatchableFile
import pl.przeor.photocleaner.geo.model.Need
import java.util.Locale
import kotlin.math.abs

/**
 * Finds files whose names are "similar" to a given file.
 *
 * Camera files are usually named `yyyyMMdd_HHmmss.ext`; a related file has the same stem with a
 * different extension (`.jpg` ↔ `.dng`, `.mp4` ↔ `.jpg`), the same timestamp prefix plus an extra
 * suffix (`20240501_120000 (0).jpg`, `20240501_120000a.mp4`), or a stem extended by a separator and
 * a suffix (`IMG_1234.jpg` ↔ `IMG_1234 (1).jpg`, `IMG_1234-edited.jpg`).
 */
object NameMatcher {
    private val TIMESTAMP_KEY = Regex("""^(\d{8}_\d{6})""")

    fun stem(name: String): String {
        val dot = name.lastIndexOf('.')
        return if (dot > 0) name.substring(0, dot) else name
    }

    fun extension(name: String): String {
        val dot = name.lastIndexOf('.')
        return if (dot > 0 && dot < name.length - 1) name.substring(dot + 1) else ""
    }

    /** The `yyyyMMdd_HHmmss` prefix, or null when the name does not start with one. */
    fun key(name: String): String? = TIMESTAMP_KEY.find(stem(name))?.groupValues?.get(1)

    /**
     * True when [other] looks like a counterpart of [base]: same stem, same timestamp key,
     * or one stem extends the other. Identical full names belong to different files only when
     * they live in different folders of the scanned tree (a copy or an export of the same shot),
     * and those are counterparts too.
     */
    fun isCandidate(base: String, other: String): Boolean {
        if (base.equals(other, ignoreCase = true)) return true
        val stemA = stem(base)
        val stemB = stem(other)
        if (stemA.equals(stemB, ignoreCase = true)) return true
        val keyA = key(base)
        if (keyA != null && keyA == key(other)) return true
        return extendsStem(stemA, stemB) || extendsStem(stemB, stemA)
    }

    /** `longer` starts with `base` and the extra part begins with a separator such as a space, `(`, `-` or `_`. */
    private fun extendsStem(base: String, longer: String): Boolean =
        longer.length > base.length &&
            longer.startsWith(base, ignoreCase = true) &&
            !longer[base.length].isLetterOrDigit()

    /**
     * Source candidates for [a] by name, best first: files that provide everything [needs] lists come
     * first, then the same media type, then the closest name length, then alphabetically.
     * Files providing none of the needed attributes are left out.
     */
    fun <T : MatchableFile> candidates(a: T, all: List<T>, needs: Set<Need> = a.needs): List<T> {
        val aStemLength = stem(a.name).length
        return all
            .filter { it !== a && needs.any(it::provides) && isCandidate(a.name, it.name) }
            .sortedWith(
                compareByDescending<T> { file -> needs.count(file::provides) }
                    .thenByDescending { it.isVideo == a.isVideo }
                    .thenBy { abs(stem(it.name).length - aStemLength) }
                    .thenBy { it.name.lowercase(Locale.ROOT) },
            )
    }
}
