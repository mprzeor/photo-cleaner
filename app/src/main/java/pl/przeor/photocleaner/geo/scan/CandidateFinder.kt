package pl.przeor.photocleaner.geo.scan

import pl.przeor.photocleaner.geo.model.MatchableFile
import pl.przeor.photocleaner.geo.model.Need
import pl.przeor.photocleaner.geo.vision.VisualSimilarity
import java.util.Locale
import kotlin.math.abs

/**
 * Proposes source files for a file "A" that lacks a GPS position. Only files that have a position
 * are considered. Two independent mechanisms each produce up to [PROPOSAL_LIMIT] candidates
 * ([Proposals]):
 *
 * **By metadata** – tiers concatenated, best tier first:
 *  1. [Kind.NAME] – similar file name (see [NameMatcher]);
 *  2. [Kind.TIME] – shot within [TIME_WINDOW_MS] before or after A;
 *  3. [Kind.NEAREST] – the files closest in time to A, whatever the distance.
 *
 * **By looks** – [Kind.VISUAL]: the files that look most alike (same place, room, scenery,
 * clothes…), most similar first (see [VisualSimilarity]). Dates and names play no part here, so a
 * file with a wrong or missing date still turns up when it looks the same. The list is always the
 * top [PROPOSAL_LIMIT] of the useful files that have a preview; entries below
 * [VISUAL_THRESHOLD] are kept and flagged as weak by the UI rather than hidden, so a calibration
 * that is off for a particular camera never empties the list. A file may appear on both lists.
 *
 * Every candidate also carries its visual similarity to A when both files have a signature, so the
 * user can judge a name- or time-based proposal by its looks too.
 */
object CandidateFinder {
    const val TIME_WINDOW_MS = 30_000L
    /** Maximum length of each of the two proposal lists. */
    const val PROPOSAL_LIMIT = 4
    const val VISUAL_THRESHOLD = VisualSimilarity.THRESHOLD

    enum class Kind { NAME, TIME, VISUAL, NEAREST }

    data class Candidate<T : MatchableFile>(
        val file: T,
        val kind: Kind,
        /** `B.captureTime - A.captureTime`, null when either time is unknown. */
        val timeDeltaMs: Long?,
        /** Which of A's missing attributes this file can supply. */
        val provides: Set<Need>,
        /** Visual similarity to A, 0..1; null when either file has no visual signature. */
        val similarity: Float? = null,
    )

    /** The two independent proposal lists for one file; [all] is their concatenation (metadata first). */
    data class Proposals<T : MatchableFile>(
        val byMetadata: List<Candidate<T>>,
        val byLooks: List<Candidate<T>>,
    ) {
        val all: List<Candidate<T>> = byMetadata + byLooks
        val isEmpty: Boolean get() = all.isEmpty()

        companion object {
            fun <T : MatchableFile> empty(): Proposals<T> = Proposals(emptyList(), emptyList())
        }
    }

    fun <T : MatchableFile> find(a: T, pool: List<T>, needs: Set<Need> = a.needs, limit: Int = PROPOSAL_LIMIT): Proposals<T> {
        if (needs.isEmpty() || limit <= 0) return Proposals.empty()
        return Proposals(byMetadata(a, pool, needs, limit), byLooks(a, pool, needs).take(limit))
    }

    /** True for a looks-based candidate whose similarity is below [VISUAL_THRESHOLD]. */
    fun isWeakLook(candidate: Candidate<*>): Boolean =
        candidate.kind == Kind.VISUAL && (candidate.similarity ?: 0f) < VISUAL_THRESHOLD

    /** Name, time-window and nearest-in-time tiers merged into one list of up to [limit], without duplicates. */
    fun <T : MatchableFile> byMetadata(a: T, pool: List<T>, needs: Set<Need> = a.needs, limit: Int = PROPOSAL_LIMIT): List<Candidate<T>> {
        if (needs.isEmpty() || limit <= 0) return emptyList()
        val result = ArrayList<Candidate<T>>(limit)
        val taken = HashSet<T>()
        fun addAll(candidates: List<Candidate<T>>) {
            for (c in candidates) {
                if (result.size >= limit) return
                if (taken.add(c.file)) result += c
            }
        }
        addAll(byName(a, pool, needs))
        if (result.size < limit) addAll(byTime(a, pool, needs))
        if (result.size < limit) addAll(nearest(a, pool, needs, limit))
        return result
    }

    fun <T : MatchableFile> byName(a: T, pool: List<T>, needs: Set<Need> = a.needs): List<Candidate<T>> =
        NameMatcher.candidates(a, pool, needs).map { candidate(a, it, Kind.NAME, needs) }

    fun <T : MatchableFile> byTime(a: T, pool: List<T>, needs: Set<Need> = a.needs): List<Candidate<T>> {
        val aTime = a.captureTime ?: return emptyList()
        return pool
            .asSequence()
            .filter { it !== a && needs.any(it::provides) }
            .mapNotNull { b ->
                val delta = (b.captureTime ?: return@mapNotNull null) - aTime
                if (abs(delta) <= TIME_WINDOW_MS) candidate(a, b, Kind.TIME, needs) else null
            }
            .sortedWith(
                compareByDescending<Candidate<T>> { it.provides.size }
                    .thenByDescending { it.file.isVideo == a.isVideo }
                    .thenBy { abs(it.timeDeltaMs ?: Long.MAX_VALUE) }
                    .thenBy { it.file.name.lowercase(Locale.ROOT) },
            )
            .toList()
    }

    /** Every useful file with a preview, the one most like A first; time and name are ignored. */
    fun <T : MatchableFile> byLooks(a: T, pool: List<T>, needs: Set<Need> = a.needs): List<Candidate<T>> {
        if (a.visual == null) return emptyList()
        return pool
            .asSequence()
            .filter { it !== a && it.visual != null && needs.any(it::provides) }
            .map { candidate(a, it, Kind.VISUAL, needs) }
            .sortedWith(
                compareByDescending<Candidate<T>> { it.similarity }
                    .thenByDescending { it.provides.size }
                    .thenByDescending { it.file.isVideo == a.isVideo }
                    .thenBy { it.file.name.lowercase(Locale.ROOT) },
            )
            .toList()
    }

    /**
     * Up to [limit] useful files with a known capture time, closest in time to A first. The pool is
     * ranked by time alone; looks are compared only for the few files that make the list.
     */
    fun <T : MatchableFile> nearest(a: T, pool: List<T>, needs: Set<Need> = a.needs, limit: Int = PROPOSAL_LIMIT): List<Candidate<T>> {
        val aTime = a.captureTime ?: return emptyList()
        return pool
            .asSequence()
            .filter { it !== a && it.captureTime != null && needs.any(it::provides) }
            .sortedWith(
                compareBy<T> { abs(it.captureTime!! - aTime) }
                    .thenByDescending { provided(it, needs).size }
                    .thenByDescending { it.isVideo == a.isVideo }
                    .thenBy { it.name.lowercase(Locale.ROOT) },
            )
            .take(limit)
            .map { candidate(a, it, Kind.NEAREST, needs) }
            .toList()
    }

    private fun <T : MatchableFile> candidate(a: T, b: T, kind: Kind, needs: Set<Need>) =
        Candidate(b, kind, timeDelta(a, b), provided(b, needs), similarity(a, b))

    private fun <T : MatchableFile> provided(b: T, needs: Set<Need>): Set<Need> = needs.filterTo(LinkedHashSet(), b::provides)

    private fun <T : MatchableFile> timeDelta(a: T, b: T): Long? {
        val ta = a.captureTime ?: return null
        val tb = b.captureTime ?: return null
        return tb - ta
    }

    private fun <T : MatchableFile> similarity(a: T, b: T): Float? {
        val sa = a.visual ?: return null
        val sb = b.visual ?: return null
        return VisualSimilarity.score(sa, sb)
    }
}
