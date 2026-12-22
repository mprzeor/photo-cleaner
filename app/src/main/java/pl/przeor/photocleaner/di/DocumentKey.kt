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
 * found again whichever folder the next write comes through. The same goes for what the
 * Duplicates part keeps of a file between two scans.
 */
object DocumentKey {
    private const val SCHEME = "content://"
    private const val TREE = "tree"
    private const val DOCUMENT = "document"

    /** The provider of the device's own storage. */
    const val STORAGE = "com.android.externalstorage.documents"

    /** How the ids begin of files reached through the root the storage provider makes of the Documents folder, and where that folder is. */
    private const val DOCUMENTS_ROOT = "home:"
    private const val DOCUMENTS_FOLDER = "primary:Documents"

    /** A document's provider and the id the document has there. */
    class Parts(val authority: String, val documentId: String)

    /**
     * What names the document behind [uri], however it was reached: its provider and its id there.
     * An address of any other shape stands for itself.
     */
    fun of(uri: String): String = parts(uri)?.let { "$DOCUMENT:${it.authority}:${oneId(it.authority, it.documentId)}" } ?: uri

    /**
     * As [of], but by the id the address has, so that the two ids of a file of Documents (see
     * [oneId]) name two documents. That is how earlier versions of the app told files apart, and
     * what they left behind may have come about without the one part knowing of the other.
     */
    fun asAddressed(uri: String): String = parts(uri)?.let { "$DOCUMENT:${it.authority}:${it.documentId}" } ?: uri

    /**
     * The one id that stands for the document [documentId] of the provider [authority], where
     * the provider has two. The device's storage offers the Documents folder of the primary
     * volume as a root of its own as well, so that the file `primary:Documents/Scans/a.jpg` is
     * also `home:Scans/a.jpg`, depending on where in the picker its folder was chosen. The id
     * under the volume stands for both. It is a name to compare and to keep things under: an
     * address to open a file at takes the id as the provider gave it. The storage of another
     * profile of the phone has that profile in front of its name (`10@com.android…`) and the same
     * two ids; its files stay apart from those of this one, since the provider is part of the name.
     */
    fun oneId(authority: String, documentId: String): String {
        if (authority.substringAfterLast('@') != STORAGE || !documentId.startsWith(DOCUMENTS_ROOT)) return documentId
        val inDocuments = documentId.substring(DOCUMENTS_ROOT.length)
        return if (inDocuments.isEmpty()) DOCUMENTS_FOLDER else "$DOCUMENTS_FOLDER/$inDocuments"
    }

    /** The provider and the id of the document behind [uri], as they are in it (see [oneId]); null for an address of any other shape. */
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
