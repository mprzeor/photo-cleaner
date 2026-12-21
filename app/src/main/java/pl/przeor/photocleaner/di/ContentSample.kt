package pl.przeor.photocleaner.di

import java.security.MessageDigest

/**
 * A fingerprint of the part of a file that a write leaves alone.
 *
 * A write that changes a file where it is touches a few ranges – the date fields of a photo, the
 * header of a video – and nothing else. When such a write is cut short, the app later has to tell
 * whether the file under that address is still the one it wrote to before it puts anything back.
 * The ranges themselves say little: they hold the old bytes or the new ones in the file that was
 * written to, and may well do so in another file from the same camera. What the write never
 * touched says more, and this is a sample of it, small enough to take from a large video.
 *
 * Timeline and Geo both use it.
 */
object ContentSample {
    private const val WINDOWS = 64
    private const val WINDOW = 4096

    /**
     * SHA-256 over a sample of the first [length] bytes of a file: all of them when the file is
     * small, otherwise [WINDOWS] windows of [WINDOW] bytes spread evenly from the start to the end.
     * Bytes inside [changed] – the ranges the write changes – are left out, so the result is the
     * same before, during and after the write. [read] hands out `size` bytes of the file from `position`.
     */
    fun of(length: Long, changed: List<LongRange>, read: (position: Long, size: Int) -> ByteArray): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        for (window in windows(length)) {
            val bytes = read(window.first, (window.last - window.first + 1).toInt())
            var from = 0
            // What lies between the changed ranges, piece by piece.
            for (range in changed.filter { it.last >= window.first && it.first <= window.last }.sortedBy { it.first }) {
                val start = (maxOf(range.first, window.first) - window.first).toInt()
                if (start > from) digest.update(bytes, from, start - from)
                from = maxOf(from, (minOf(range.last, window.last) - window.first + 1).toInt())
            }
            if (bytes.size > from) digest.update(bytes, from, bytes.size - from)
        }
        return digest.digest()
    }

    /** The windows of a file of [length] bytes, in order and without overlap. */
    internal fun windows(length: Long): List<LongRange> {
        if (length <= 0) return emptyList()
        if (length <= WINDOWS.toLong() * WINDOW) return listOf(0 until length)
        val last = length - WINDOW
        return (0 until WINDOWS).map { index ->
            val start = last / (WINDOWS - 1) * index + last % (WINDOWS - 1) * index / (WINDOWS - 1)
            start until start + WINDOW
        }
    }
}
