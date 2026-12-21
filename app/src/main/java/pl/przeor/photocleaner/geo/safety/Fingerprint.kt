package pl.przeor.photocleaner.geo.safety

import pl.przeor.photocleaner.geo.meta.FilePatch
import pl.przeor.photocleaner.geo.meta.RandomAccessTarget
import pl.przeor.photocleaner.geo.meta.sha256
import java.io.IOException

/** Thrown when a file no longer holds what a write left in it, so that write cannot be taken back safely. */
class FileChangedException(name: String) :
    IOException("$name was changed after the position was written, so that write can no longer be undone")

/**
 * What a verified write left in a file, reduced to what it takes to recognise it later: the size
 * and a SHA-256 of every range the write produced – the whole file for a replaced photo, the
 * rewritten parts for a patched video. An undo checks it first: putting the old bytes back into a
 * file that something has changed since (the Timeline part setting its date, another app) would
 * silently discard that change.
 */
class Fingerprint private constructor(private val size: Long, private val ranges: List<Range>) {

    private class Range(val offset: Long, val length: Long, val digest: ByteArray)

    /** True when [target] still has the size and, in every range, the bytes the write left there. */
    fun matches(target: RandomAccessTarget): Boolean {
        if (target.size() != size) return false
        return ranges.all { target.sha256(it.offset, it.length).contentEquals(it.digest) }
    }

    companion object {
        /** Of the whole content of [target] as it is now. */
        fun ofWhole(target: RandomAccessTarget): Fingerprint = ofRanges(target, listOf(0L to target.size()))

        /** Of the ranges [patch] writes, as [target] holds them now – that is, right after the patch was applied and verified. */
        fun ofPatched(target: RandomAccessTarget, patch: FilePatch): Fingerprint =
            ofRanges(target, patch.writes.map { it.offset to it.bytes.size.toLong() })

        private fun ofRanges(target: RandomAccessTarget, ranges: List<Pair<Long, Long>>): Fingerprint =
            Fingerprint(target.size(), ranges.map { (offset, length) -> Range(offset, length, target.sha256(offset, length)) })
    }
}
