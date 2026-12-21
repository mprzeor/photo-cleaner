package pl.przeor.photocleaner.timeline.model

import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/** The time zone a file is shown in, and why. */
data class ZoneInfo(val zone: ZoneId, val source: ZoneSource)

/** The facts about one file that decide its display zone. */
data class ZoneCandidate(val key: String, val instant: Long, val ownOffset: ZoneOffset?, val kind: Kind) {
    enum class Kind {
        /** Photo with a metadata date: its EXIF time is local time, so without an offset the device zone round-trips it. */
        PHOTO,
        /** Video with a metadata date: `mvhd` is UTC, so without a text date the zone has to be inferred. */
        VIDEO,
        /** No metadata date: placed by file name or modification time, in the device zone. */
        UNDATED,
    }
}

/**
 * Decides the zone every file is displayed (and sorted) in:
 *  - a file with its own offset (EXIF `OffsetTimeOriginal`, QuickTime creation date) uses it;
 *  - a dated photo without one uses the device zone (its EXIF time is local time, so this round-trips);
 *  - a dated video without one is a bare UTC instant, so it borrows the zone of the nearest photo
 *    (or zone-bearing video) taken within [MAX_GAP_MILLIS]; failing that, the device zone.
 *
 * This keeps a video dropped next to a photo next to it after the write, even when the photos were
 * taken in another time zone than the one the device is in now.
 */
class ZoneResolver private constructor(
    private val device: ZoneId,
    private val anchorInstants: LongArray,
    private val anchorZones: Array<ZoneInfo>,
    private val zones: Map<String, ZoneInfo>,
) {
    fun zoneOf(key: String): ZoneInfo = zones[key] ?: ZoneInfo(device, ZoneSource.DEVICE)

    /**
     * Zone a zone-less video at [instant] is (or, after a move, will be) shown in: that of the
     * nearest file that has one. A date taken from a file name is read in the same zone.
     */
    fun inferAt(instant: Long): ZoneInfo {
        if (anchorInstants.isEmpty()) return ZoneInfo(device, ZoneSource.DEVICE)
        var idx = anchorInstants.binarySearch(instant)
        if (idx < 0) idx = -idx - 1
        var best = -1
        var bestGap = Long.MAX_VALUE
        for (i in intArrayOf(idx - 1, idx)) {
            if (i in anchorInstants.indices) {
                val gap = abs(anchorInstants[i] - instant)
                if (gap < bestGap) {
                    bestGap = gap
                    best = i
                }
            }
        }
        if (best < 0 || bestGap > MAX_GAP_MILLIS) return ZoneInfo(device, ZoneSource.DEVICE)
        return anchorZones[best]
    }

    companion object {
        /** A video borrows a zone only from a photo taken at most this long before or after it. */
        val MAX_GAP_MILLIS: Long = TimeUnit.DAYS.toMillis(7)

        fun empty(device: ZoneId): ZoneResolver = resolve(emptyList(), device)

        fun forItems(items: List<MediaItem>, device: ZoneId): ZoneResolver =
            resolve(items.map { it.toZoneCandidate() }, device)

        fun resolve(candidates: List<ZoneCandidate>, device: ZoneId): ZoneResolver {
            val anchors = candidates
                .filter { it.ownOffset != null || it.kind == ZoneCandidate.Kind.PHOTO }
                .sortedBy { it.instant }
            val instants = LongArray(anchors.size) { anchors[it].instant }
            val anchorZones = Array(anchors.size) { i ->
                val offset = anchors[i].ownOffset
                if (offset != null) ZoneInfo(offset, ZoneSource.INFERRED) else ZoneInfo(device, ZoneSource.DEVICE)
            }
            val lookup = ZoneResolver(device, instants, anchorZones, emptyMap())
            val zones = HashMap<String, ZoneInfo>(candidates.size * 2)
            for (candidate in candidates) {
                val offset = candidate.ownOffset
                zones[candidate.key] = when {
                    offset != null -> ZoneInfo(offset, ZoneSource.FILE)
                    candidate.kind == ZoneCandidate.Kind.VIDEO -> lookup.inferAt(candidate.instant)
                    else -> ZoneInfo(device, ZoneSource.DEVICE)
                }
            }
            return ZoneResolver(device, instants, anchorZones, zones)
        }
    }
}

fun MediaItem.toZoneCandidate(): ZoneCandidate = ZoneCandidate(
    key = key,
    instant = timelineTime,
    ownOffset = zoneOffset,
    kind = when {
        takenAt == null -> ZoneCandidate.Kind.UNDATED
        isVideo -> ZoneCandidate.Kind.VIDEO
        else -> ZoneCandidate.Kind.PHOTO
    },
)
