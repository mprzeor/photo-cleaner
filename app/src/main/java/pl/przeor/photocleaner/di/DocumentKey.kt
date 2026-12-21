package pl.przeor.photocleaner.di

import java.io.ByteArrayOutputStream

/**
 * Tells whether two document addresses mean the same file.
 *
 * A file inside a picked folder is addressed through that folder:
 * `content://<provider>/tree/<picked folder>/document/<file>`. The same photo reached through
 * `DCIM` and through `DCIM/Camera` has two addresses that differ as text. Geo and Timeline each
 * have a folder of their own, and each can be pointed at another one at any time, so what is kept
 * about a file between two writes – an unfinished save, a copy to put it back with – has to be
 * found again whichever folder the next write comes through.
 */
object DocumentKey {
    private const val SCHEME = "content://"
    private const val TREE = "tree"
    private const val DOCUMENT = "document"

    /** A document's provider and the id the document has there. */
    class Parts(val authority: String, val documentId: String)

    /**
     * What names the document behind [uri], however it was reached: its provider and its id there.
     * An address of any other shape stands for itself.
     */
    fun of(uri: String): String = parts(uri)?.let { "$DOCUMENT:${it.authority}:${it.documentId}" } ?: uri

    /** The provider and the id of the document behind [uri]; null for an address of any other shape. */
    fun parts(uri: String): Parts? {
        if (!uri.startsWith(SCHEME)) return null
        val rest = uri.substring(SCHEME.length)
        val slash = rest.indexOf('/')
        if (slash <= 0) return null
        val authority = rest.substring(0, slash)
        val segments = rest.substring(slash + 1).substringBefore('?').substringBefore('#').split('/')
        val document = when {
            segments.size == 4 && segments[0] == TREE && segments[2] == DOCUMENT -> segments[3]
            segments.size == 2 && segments[0] == DOCUMENT -> segments[1]
            else -> return null
        }
        if (document.isEmpty()) return null
        return Parts(authority, decode(document))
    }

    /** True when [first] and [second] address the same document. */
    fun same(first: String, second: String): Boolean = first == second || of(first) == of(second)

    /** Undoes the percent-encoding of one path segment, so that `%2F` and `%2f` are one id. */
    private fun decode(segment: String): String {
        if ('%' !in segment) return segment
        val bytes = segment.toByteArray(Charsets.UTF_8)
        val out = ByteArrayOutputStream(bytes.size)
        var i = 0
        while (i < bytes.size) {
            if (bytes[i] == '%'.code.toByte() && i + 2 < bytes.size) {
                val high = Character.digit(bytes[i + 1].toInt().toChar(), 16)
                val low = Character.digit(bytes[i + 2].toInt().toChar(), 16)
                if (high >= 0 && low >= 0) {
                    out.write(high * 16 + low)
                    i += 3
                    continue
                }
            }
            out.write(bytes[i].toInt())
            i++
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }
}
