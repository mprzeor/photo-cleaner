package pl.przeor.photocleaner.timeline.io

import java.io.File
import java.io.IOException
import java.io.InputStream

/**
 * How Timeline opens a document when it needs the bytes exactly as they are stored: to copy a file
 * it is about to rewrite as a whole, and to compare a document with what was written to it.
 *
 * Since Android 12 a read-only open of a file on shared storage is routed through the media
 * provider, which may blank the GPS position for the caller. A read/write open is served straight
 * from the file (the Geo part reads positions the same way, see its `MediaAccess`). A copy with the
 * position blanked would be written back as the new file – and kept as the copy for undo – so the
 * position would be lost for good. Read-only is therefore only the fallback, for providers that
 * offer nothing else, and no fallback at all for the providers that blank (see [modesFor]).
 *
 * It also says how a document is opened to be replaced ([REPLACING_MODES]), and when what was
 * read counts as the whole document ([requireComplete], [readWhole]).
 */
internal object ExactRead {
    /** Open modes in the order they are tried. */
    val MODES: List<String> = listOf("rw", "r")

    /** The one mode that reads a file on shared storage as it is stored. */
    private val EXACT_ONLY: List<String> = listOf("rw")

    /**
     * The modes a document is opened in to be replaced with new content, in the order they are
     * tried. Both cut the document off first, so a write that stops half-way leaves the beginning
     * of the new content and nothing else, which is what the app later recognises an unfinished
     * save by. Plain `w` is not among them: a provider may write it over the old content without
     * cutting it, and the mix of the two that an interrupted write leaves reads as another file.
     */
    val REPLACING_MODES: List<String> = listOf("rwt", "wt")

    /**
     * The providers that serve the phone's own storage. They hand a read-only caller the file
     * through the media provider, and that is the view with the position blanked.
     */
    private val BLANKING_AUTHORITIES = setOf(
        "com.android.externalstorage.documents",
        "com.android.providers.media.documents",
        "com.android.providers.downloads.documents",
        "media",
    )

    /**
     * The provider an authority names. A document of another user or profile of the phone has
     * that user in front (`10@com.android.externalstorage.documents`); it is the same provider.
     */
    fun providerOf(authority: String?): String? = authority?.substringAfterLast('@')

    /**
     * The open modes to try for a document of the provider [authority]. For the phone's own storage
     * that is read/write alone: when it cannot be had – even for a passing reason – a read-only
     * copy must not stand in for it, because it would be written back without the position. The
     * file is then not read, and so not written, at all.
     */
    fun modesFor(authority: String?): List<String> = if (providerOf(authority) in BLANKING_AUTHORITIES) EXACT_ONLY else MODES

    /** What [open] returns for the first of [modes] it accepts; throws the last failure when it accepts none ([otherwise] when there was none). */
    fun <T : Any> open(modes: List<String> = MODES, otherwise: String = "Cannot open the file for reading", open: (mode: String) -> T?): T {
        var failure: Exception? = null
        for (mode in modes) {
            try {
                open(mode)?.let { return it }
            } catch (e: Exception) {
                failure = e
            }
        }
        throw failure ?: IOException(otherwise)
    }

    /**
     * Refuses a copy that is not the whole file. A provider that streams a document (cloud storage)
     * can stop half-way and the reader sees an ordinary end of the stream; a photo cut off after its
     * headers would then be written back as the new file and kept as the copy for undo.
     * [expected] is the size the file is known to have, or negative when nobody knows it – and then
     * there is nothing to hold the copy against, so it is refused as well ([requireKnownSize]).
     */
    fun requireComplete(copied: Long, expected: Long) {
        requireKnownSize(expected)
        if (copied != expected) {
            throw IOException("Only $copied of $expected bytes of the file could be read, so nothing was written to it")
        }
    }

    /**
     * Refuses a document whose size neither the descriptor nor the provider's listing tells
     * ([expected] is negative). Reading it twice and comparing would not do: a provider that
     * serves the part of a file it has at hand serves the same part both times.
     */
    fun requireKnownSize(expected: Long) {
        if (expected < 0) {
            throw IOException("The provider does not say how large this file is, so the app cannot tell whether it read all of it, and nothing was written to it")
        }
    }

    /**
     * Hands [read] the document's bytes from [input] and returns what it makes of them – but only
     * when the stream turns out to hold all [expected] bytes of the document (see [requireComplete]).
     * What [read] concluded from a stream that broke off, or was empty because the provider failed,
     * is not passed on: the beginning of a document says nothing about the rest.
     */
    fun <T> readWhole(input: InputStream, expected: Long, read: (InputStream) -> T): T {
        requireKnownSize(expected)
        val counted = Counted(input)
        val result = read(counted)
        // Whatever [read] left unread still has to be there.
        val rest = ByteArray(BUFFER)
        while (counted.read(rest) >= 0) {
            // counted as it goes by
        }
        requireComplete(counted.count, expected)
        return result
    }

    private class Counted(private val input: InputStream) : InputStream() {
        var count = 0L
            private set

        override fun read(): Int = input.read().also { if (it >= 0) count++ }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            input.read(buffer, offset, length).also { if (it > 0) count += it }
    }

    /**
     * True when the document read from [input], [size] bytes long, holds exactly the bytes of
     * [expected]. As in [readWhole] the stream has to give all of the document: one that ends
     * where [expected] does while the document goes on is not that content, and one that cannot
     * be read to its end throws, which says nothing either way.
     */
    fun holdsExactly(input: InputStream, size: Long, expected: File): Boolean {
        requireKnownSize(size)
        if (size != expected.length()) return false
        return readWhole(input, size) { actual -> expected.inputStream().buffered().use { wanted -> sameBytes(actual, wanted) } }
    }

    /** True when [first] and [second] hold the same bytes to their ends. */
    fun sameBytes(first: InputStream, second: InputStream): Boolean {
        val a = ByteArray(BUFFER)
        val b = ByteArray(BUFFER)
        while (true) {
            val n = readFully(first, a)
            if (readFully(second, b) != n) return false
            if (n == 0) return true
            for (i in 0 until n) if (a[i] != b[i]) return false
        }
    }

    /** Fills [buffer] from [input] as far as the stream goes, up to [limit] bytes; returns the number of bytes read. */
    fun readFully(input: InputStream, buffer: ByteArray, limit: Int = buffer.size): Int {
        var total = 0
        while (total < limit) {
            val n = input.read(buffer, total, limit - total)
            if (n < 0) break
            total += n
        }
        return total
    }

    private const val BUFFER = 64 * 1024
}
