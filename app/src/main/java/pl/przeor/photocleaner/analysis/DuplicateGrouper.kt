package pl.przeor.photocleaner.analysis

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import pl.przeor.photocleaner.vision.VisualSimilarity
import java.util.stream.Collectors
import kotlin.math.abs

/**
 * Turns a flat list of features into duplicate groups for the given settings.
 *
 * The best photo of all takes the photos that match it, then the best of those left does the same,
 * and so on. So every photo in a group matches the best one there, and a series that slowly turns
 * into another scene does not become one group.
 *
 * This is a `suspend` function so a running computation can be cancelled when the user
 * moves a slider again before it finishes.
 */
object DuplicateGrouper {

    private val bestFirst = compareByDescending<ImageFeatures> { it.pixels }
        .thenByDescending { it.size }
        .thenBy { it.effectiveTime }
        .thenBy { it.key }

    suspend fun group(features: List<ImageFeatures>, s: MatchSettings): List<DuplicateGroup> {
        if (features.size < 2 || !s.anyVisualEnabled) return emptyList()

        val groups = ArrayList<DuplicateGroup>()
        var left = features.sortedWith(bestFirst)
        while (left.size > 1) {
            currentCoroutineContext().ensureActive()
            val best = left.first()
            // On several cores: the look of thousands of photos takes seconds to compare.
            val rest = left.drop(1).parallelStream().collect(Collectors.partitioningBy { matches(best, it, s) })
            val same = rest.getValue(true)
            if (same.isNotEmpty()) groups += DuplicateGroup(listOf(best) + same)
            left = rest.getValue(false)
        }
        return groups.sortedByDescending { it.reclaimableBytes }
    }

    /** Decides whether two photos should be linked under the given settings. */
    fun matches(a: ImageFeatures, b: ImageFeatures, s: MatchSettings): Boolean {
        // --- constraints -------------------------------------------------------
        if (s.timeEnabled) {
            if (abs(a.effectiveTime - b.effectiveTime) > s.timeMaxMinutes * 60_000L) return false
        }
        if (s.geoEnabled) {
            if (a.hasLocation && b.hasLocation) {
                val d = Similarity.distanceMeters(a.latitude!!, a.longitude!!, b.latitude!!, b.longitude!!)
                if (d > s.geoMaxDistanceMeters) return false
            } else if (!s.geoSkipIfMissing) {
                return false
            }
        }

        // --- visual algorithms --------------------------------------------------
        var checked = 0
        var passed = 0

        if (s.pHashEnabled) {
            checked++
            val ok = Similarity.hamming(a.pHash, b.pHash) <= s.pHashMaxDistance
            if (ok) passed++ else if (s.requireAllVisual) return false
            if (ok && !s.requireAllVisual) return true
        }
        if (s.dHashEnabled) {
            checked++
            val ok = Similarity.hamming(a.dHash, b.dHash) <= s.dHashMaxDistance
            if (ok) passed++ else if (s.requireAllVisual) return false
            if (ok && !s.requireAllVisual) return true
        }
        if (s.aHashEnabled) {
            checked++
            val ok = Similarity.hamming(a.aHash, b.aHash) <= s.aHashMaxDistance
            if (ok) passed++ else if (s.requireAllVisual) return false
            if (ok && !s.requireAllVisual) return true
        }
        if (s.histogramEnabled) {
            checked++
            val ok = Similarity.histogramIntersection(a.histogram, b.histogram) >= s.histogramMinSimilarity
            if (ok) passed++ else if (s.requireAllVisual) return false
            if (ok && !s.requireAllVisual) return true
        }

        if (s.lookEnabled) {
            checked++
            val ok = VisualSimilarity.score(a.look, b.look) >= s.lookMinSimilarity
            if (ok) passed++ else if (s.requireAllVisual) return false
            if (ok && !s.requireAllVisual) return true
        }

        return checked > 0 && passed == checked
    }
}
