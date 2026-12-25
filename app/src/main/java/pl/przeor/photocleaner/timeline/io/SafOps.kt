package pl.przeor.photocleaner.timeline.io

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.system.Os
import android.system.OsConstants
import pl.przeor.photocleaner.di.FolderListing
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream

/** Thin wrappers over DocumentsContract for the folder picked with ACTION_OPEN_DOCUMENT_TREE. */
object SafOps {

    data class ChildDoc(
        val uri: Uri,
        val documentId: String,
        val name: String,
        val mime: String,
        val size: Long,
        val lastModified: Long,
    ) {
        val isDirectory: Boolean get() = mime == DocumentsContract.Document.MIME_TYPE_DIR
    }

    private val PROJECTION = arrayOf(
        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        DocumentsContract.Document.COLUMN_MIME_TYPE,
        DocumentsContract.Document.COLUMN_SIZE,
        DocumentsContract.Document.COLUMN_LAST_MODIFIED,
    )

    /** Human-readable folder name, e.g. `Internal storage/DCIM/Camera`. */
    fun displayName(treeUri: Uri): String {
        val id = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull() ?: return treeUri.toString()
        val volume = id.substringBefore(':')
        val path = id.substringAfter(':', "")
        val volumeName = if (volume == PRIMARY_VOLUME) "Internal storage" else volume
        return if (path.isEmpty()) volumeName else "$volumeName/$path"
    }

    /**
     * Direct children of the document [parentDocumentId] inside the tree [treeUri], all of them
     * (see [FolderListing]). [checkActive] runs before each question and each wait while the
     * folder is still loading.
     */
    fun listChildren(resolver: ContentResolver, treeUri: Uri, parentDocumentId: String, checkActive: () -> Unit = {}): List<ChildDoc> {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocumentId)
        return FolderListing.whole({ FolderListing.ask(resolver, childrenUri, PROJECTION) { readRow(treeUri, it) } }, checkActive)
    }

    /** Fresh size / modification time of one document, e.g. after it has been rewritten. */
    fun queryDocument(resolver: ContentResolver, treeUri: Uri, documentUri: Uri): ChildDoc? =
        resolver.query(documentUri, PROJECTION, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) readRow(treeUri, cursor) else null
        }

    class NameTakenException(name: String) : IOException("This folder already has a file named $name")

    /**
     * Gives the document the name [newName] and returns it as it then is. The phone's storage
     * never overwrites a file: when the name is taken, it adds a number to it. The document then
     * gets its old name back, and this throws.
     */
    fun rename(resolver: ContentResolver, treeUri: Uri, document: Uri, oldName: String, newName: String): ChildDoc {
        // On the phone's storage an id is a path, so it tells where a file of the new name would be.
        val wanted = DocumentsContract.getDocumentId(document).removeSuffix(oldName) + newName
        val inTheWay = runCatching { queryDocument(resolver, treeUri, DocumentsContract.buildDocumentUriUsingTree(treeUri, wanted)) }
        if (inTheWay.getOrNull() != null) throw NameTakenException(newName)
        return renameExactly(document, oldName, newName) { uri, name ->
            DocumentsContract.renameDocument(resolver, uri, name)?.let { queryDocument(resolver, treeUri, it) }
                ?: throw IOException("The storage did not rename the file")
        }
    }

    /** [rename], with [give] having the storage rename a document. */
    internal fun renameExactly(document: Uri, oldName: String, newName: String, give: (Uri, String) -> ChildDoc): ChildDoc {
        val renamed = give(document, newName)
        if (renamed.name == newName) return renamed
        val _ = give(renamed.uri, oldName)
        throw NameTakenException(newName)
    }

    /**
     * True only when the document is known to be gone: its provider says so, while the place it
     * was in is there (see [Presence.isGone]). A document that cannot be opened is not thereby
     * gone. Its SD card may be out, its provider offline, the app's access to the folder
     * withdrawn – and then whatever the app still holds for that document has to be kept until it
     * is back.
     */
    fun isGone(context: Context, uri: Uri): Boolean = try {
        val resolver = context.contentResolver
        Presence.isGone(
            local = Presence.isLocal(uri.authority),
            document = answer(resolver, uri),
            folder = pickedFolderOf(uri)?.let { answer(resolver, it) },
        )
    } catch (e: Exception) {
        false // no access any more, or a provider that does not say: not known to be gone
    }

    /** What the provider says when asked for the document [uri]. */
    private fun answer(resolver: ContentResolver, uri: Uri): Presence.Answer = try {
        val cursor = resolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null)
        cursor?.use {
            val extras = it.extras
            when {
                extras?.getBoolean(DocumentsContract.EXTRA_LOADING) == true -> Presence.Answer.UNCLEAR
                extras?.getString(DocumentsContract.EXTRA_ERROR) != null -> Presence.Answer.UNCLEAR
                it.moveToFirst() -> Presence.Answer.ROW
                else -> Presence.Answer.NO_ROW
            }
        } ?: Presence.Answer.NOTHING
    } catch (e: Exception) {
        Presence.Answer.UNCLEAR
    }

    /** The folder [uri] was reached through, as a document; null when [uri] is not a document inside a picked folder. */
    private fun pickedFolderOf(uri: Uri): Uri? =
        runCatching { DocumentsContract.buildDocumentUriUsingTree(uri, DocumentsContract.getTreeDocumentId(uri)) }.getOrNull()

    private const val PRIMARY_VOLUME = "primary"

    private fun readRow(treeUri: Uri, cursor: android.database.Cursor): ChildDoc? {
        val documentId = cursor.getString(0) ?: return null
        val name = cursor.getString(1) ?: return null
        return ChildDoc(
            uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId),
            documentId = documentId,
            name = name,
            mime = cursor.getString(2) ?: "",
            size = if (cursor.isNull(3)) 0L else cursor.getLong(3),
            lastModified = if (cursor.isNull(4)) 0L else cursor.getLong(4),
        )
    }

    /** A descriptor that reads the document's bytes exactly as they are stored (see [ExactRead]). */
    private fun openExact(resolver: ContentResolver, uri: Uri): ParcelFileDescriptor =
        ExactRead.open(ExactRead.modesFor(uri.authority)) { mode -> resolver.openFileDescriptor(uri, mode) }

    /**
     * Hands [read] the document's bytes exactly as they are stored, and returns what it makes of
     * them only when all of the document could be read (see [ExactRead.readWhole]); throws
     * otherwise. So a stream that a provider cut short, or left empty because it failed, is never
     * taken for the document.
     */
    fun <T> readExact(resolver: ContentResolver, uri: Uri, read: (InputStream) -> T): T =
        openExact(resolver, uri).use {
            val result = FileInputStream(it.fileDescriptor).buffered().use { input ->
                ExactRead.readWhole(input, sizeOf(resolver, uri, it), read)
            }
            it.checkError() // a provider that failed while streaming says so here; the stream just ends
            result
        }

    /** Copies [source] to a local file, byte for byte; throws when the copy is not the whole document. */
    fun copyToFile(resolver: ContentResolver, source: Uri, target: File) {
        openExact(resolver, source).use {
            val expected = sizeOf(resolver, source, it)
            ExactRead.requireKnownSize(expected) // before a long download that would be refused anyway
            val copied = FileInputStream(it.fileDescriptor).use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            }
            it.checkError() // as in [readExact]
            ExactRead.requireComplete(copied, expected)
        }
    }

    /** The size of the document open as [descriptor]: a file knows its own; for one that is streamed the provider's listing has to do. Negative when neither tells. */
    private fun sizeOf(resolver: ContentResolver, uri: Uri, descriptor: ParcelFileDescriptor): Long =
        descriptor.statSize.takeIf { it >= 0 } ?: listedSize(resolver, uri)

    /** The size the provider lists for [uri]; negative when it does not tell (some list 0 for "unknown"). */
    private fun listedSize(resolver: ContentResolver, uri: Uri): Long = runCatching {
        resolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0).takeIf { it > 0 } else null
        }
    }.getOrNull() ?: -1L

    /**
     * Replaces the content of [target] with [source]; truncates so a shorter result leaves no stale bytes.
     * The document is incomplete until this returns, so call it only through [SafeReplace], which
     * keeps [source] until the write has been verified.
     */
    fun writeFromFile(resolver: ContentResolver, target: Uri, source: File) {
        val pfd = ExactRead.open(ExactRead.REPLACING_MODES, "Cannot open the file for writing") { mode ->
            resolver.openFileDescriptor(target, mode)
        }
        pfd.use {
            // A provider without random access hands out a pipe. It cannot be cut to length or
            // flushed to storage (both fail on a pipe although every byte arrived), and it needs
            // neither: the provider replaces the document with what it receives. Whether that
            // worked is what the comparison after the write tells, here as for a file.
            val isFile = runCatching { OsConstants.S_ISREG(Os.fstat(it.fileDescriptor).st_mode) }.getOrDefault(true)
            FileOutputStream(it.fileDescriptor).use { output ->
                source.inputStream().use { input -> input.copyTo(output) }
                if (isFile) {
                    try {
                        output.channel.truncate(source.length())
                    } catch (_: Exception) {
                        // A provider that cannot truncate; the comparison after the write tells whether it mattered.
                    }
                    output.fd.sync()
                } else {
                    output.flush()
                }
            }
        }
    }

    /** SHA-256 of the document's current content; throws when not all of it could be read. */
    fun digest(resolver: ContentResolver, uri: Uri): ByteArray = readExact(resolver, uri) { ContentDigest.of(it) }

    /**
     * SHA-256 of whatever the document's stream gives, opened the way its bytes are stored (see
     * [ExactRead]). Unlike [digest] it does not ask how large the document is, so it proves
     * something only when held against the digest of content that is known in full – a copy the
     * app has just written: a stream that was cut short does not add up to that.
     */
    fun digestOfStream(resolver: ContentResolver, uri: Uri): ByteArray =
        openExact(resolver, uri).use {
            val digest = FileInputStream(it.fileDescriptor).buffered().use { input -> ContentDigest.of(input) }
            it.checkError() // as in [readExact]
            digest
        }

    /** True when the document [uri] holds exactly the bytes of [expected]. */
    fun sameContent(resolver: ContentResolver, uri: Uri, expected: File): Boolean {
        // Read the same way the content was copied: a read-only view with the position blanked
        // would never match a file that has one.
        // And as completely: a stream that ends where [expected] does proves nothing while the
        // document goes on, or while the provider failed in the middle of it.
        openExact(resolver, uri).use {
            val same = FileInputStream(it.fileDescriptor).buffered().use { actual ->
                ExactRead.holdsExactly(actual, sizeOf(resolver, uri, it), expected)
            }
            it.checkError() // as in [readExact]
            return same
        }
    }
}
