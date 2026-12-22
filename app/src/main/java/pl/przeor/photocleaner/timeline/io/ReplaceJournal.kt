package pl.przeor.photocleaner.timeline.io

import pl.przeor.photocleaner.di.DocumentKey
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.Collections
import java.util.UUID

/**
 * Makes "replace the whole content of a document" survive the app being killed half-way.
 *
 * The Storage Access Framework can only overwrite a document where it is, so for a moment the
 * document is incomplete. Before that moment the finished new content is stored in [dir] together
 * with a journal entry naming its target. The entry is removed only after the document has been
 * read back and matches. If the process dies in between, [recover] repeats the write on the next
 * start. A file in [dir] without a journal entry belongs to a write that never touched its target.
 *
 * While an entry exists its target may be incomplete, and the entry will be written over what the
 * target holds by then. Anything that is about to write to a document therefore calls [finish]
 * for it first. A document is known by what it is, not by the address it was written through
 * (see [DocumentKey]): the same photo can be reached through more than one picked folder.
 *
 * An entry is only ever written over what its own save found or left in the document: the content
 * the save replaced, or a part of the new content (see [recognises]). Under the address of a photo
 * that was cut short the user may since have put another one, and that one is not overwritten.
 * The entry says what it belongs to and carries a checksum of itself and of the content, so a
 * damaged entry is not followed to another document, and damaged content is not written anywhere.
 *
 * [rescue] is asked to keep the content somewhere the user can reach when it cannot be written to
 * its target any more: the target no longer exists or now holds something else, or the entry
 * itself is damaged. It returns the new location, or null to leave the entry for a later attempt.
 */
class ReplaceJournal(
    private val dir: File,
    private val sink: Sink,
    private val rescue: (name: String, data: File) -> File? = { _, _ -> null },
    /** The [ContentDigest] of the content of a save; a test passes its own to see when it is taken. */
    private val digestOf: (File) -> ByteArray = { ContentDigest.of(it) },
) {
    interface Sink {
        /** Replaces the content of [target] with [source] and flushes it to storage. */
        fun write(target: String, source: File)

        /** True when [target] now holds exactly the bytes of [expected]. */
        fun matches(target: String, expected: File): Boolean

        /**
         * Hands [read] what [target] holds now, exactly as it is stored, and returns what it makes
         * of it. Throws when not all of the document could be read: a stream that broke off, or
         * came empty because the provider failed, must not be taken for the document.
         */
        fun <T> read(target: String, read: (InputStream) -> T): T

        /**
         * True only when [target] is known to be gone. A document that cannot be opened is not
         * thereby gone: its SD card may be out or its provider offline, and it is back tomorrow.
         */
        fun isGone(target: String): Boolean
    }

    data class Recovered(val name: String, val state: State, val detail: String? = null) {
        enum class State {
            /** The interrupted write was completed. */
            FINISHED,
            /** It failed again; the content is kept and the write is retried on the next start. */
            PENDING,
            /** The target no longer exists; the content was moved to the location in `detail`. */
            RESCUED,
            /** The entry is damaged, so nobody knows where the content belongs; it was moved to the location in `detail`. */
            SALVAGED,
            /** The target now holds something the save neither found nor left there; it was left alone and the content moved to the location in `detail`. */
            REPLACED,
            /** A write that changes the file where it is was cut short; the file was put back as it was before. */
            REVERTED,
            /** Such a write was cut short and the file has been changed by someone else since; it was left alone. */
            CHANGED,
            /** The record of such a write is damaged, so nobody can tell which file it was for; the record was set aside and no file touched. */
            DAMAGED,
        }
    }

    /**
     * [digest] is the [ContentDigest] of the content to write, [replaces] that of the content the
     * save found in the document. Both are null in an entry recorded by an earlier version of the
     * app, which is then completed without these checks, as it was then.
     */
    private class Entry(val target: String, val name: String, val length: Long, val digest: ByteArray?, val replaces: ByteArray?)

    /** An unfinished save whose entry and content are both intact. */
    private class Save(val id: String, val journal: File, val data: File, val entry: Entry)

    /** A new file inside the journal directory to build the replacement content in; hand it to [commit] or delete it. */
    fun newWorkFile(): File {
        if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) throw IOException("Cannot create the work folder")
        return File(dir, "${UUID.randomUUID()}$WORK").also { live += it.absolutePath }
    }

    /**
     * Replaces the content of [target] with [content] (a file from [newWorkFile]). The call
     * consumes [content] once it gets as far as writing; when it fails before that, nothing was
     * written to [target] and [content] is still where it was, for the caller to keep or delete.
     * When the write fails twice the journal entry stays, so the next start completes it.
     * [replaces] is the [ContentDigest] of what [target] holds now – the content [content] was made
     * from. A save that has to be completed later recognises its document by it.
     */
    fun commit(target: String, name: String, content: File, replaces: ByteArray) {
        val id = UUID.randomUUID().toString()
        val data = File(dir, "$id$DATA")
        val journal = File(dir, "$id$JOURNAL")
        live += data.absolutePath
        try {
            // Until the entry is on disk nothing is written to the target, so a failure up to
            // there hands [content] back as it came: for an undo it is the only copy of the original.
            val moved = content.renameTo(data)
            try {
                if (!moved) content.copyTo(data, overwrite = true)
                sync(data)
                // Taken before the look at the target, not after: reading a large file takes a
                // while, and nothing slow may stand between that look and the write.
                val digest = digestOf(data)
                // The content was made from a copy that is seconds old, minutes for a large file, and
                // the lock this app writes under does not hold other apps off: one of them may have
                // put something else there since.
                if (!sink.read(target) { ContentDigest.of(it).contentEquals(replaces) }) {
                    throw IOException("The file was changed while its new version was being prepared, so nothing was written to it. Try again")
                }
                writeEntry(journal, Entry(target, name, data.length(), digest, replaces))
            } catch (e: Exception) {
                File(dir, journal.name + TEMP).delete()
                if (moved && !data.renameTo(content)) {
                    try {
                        data.copyTo(content, overwrite = true)
                    } catch (_: IOException) {
                        // It could not be handed back; the failure that led here is the one to report.
                    }
                }
                data.delete()
                throw e
            }
            content.delete() // where it was copied rather than moved
            // From here on the target may be incomplete at any moment, so the entry must exist first.
            try {
                apply(target, data)
            } catch (first: Exception) {
                try {
                    // Again only over what this save found or left there, as when it is completed later.
                    if (!sink.read(target) { recognises(it, data, replaces) }) {
                        throw IOException("the file no longer holds what this save found or left in it")
                    }
                    apply(target, data)
                } catch (second: Exception) {
                    throw IOException(
                        "Writing the file was interrupted (${second.message ?: second.javaClass.simpleName}). " +
                            "The finished copy is kept and the write will be completed when the app starts again.",
                        second,
                    )
                }
            }
            journal.delete()
            data.delete()
        } finally {
            live -= data.absolutePath
            live -= content.absolutePath
        }
    }

    /**
     * Completes the writes to [target] that an earlier [commit] had to leave unfinished. Call it
     * before reading [target] for a new write: until then the document may be incomplete, and the
     * next start would repeat the unfinished write over whatever was saved in the meantime.
     * Throws, and nothing must be written, when a write still cannot be completed; its entry stays
     * for the next attempt. Throws as well when [target] turns out to hold another file than the
     * one that was being saved: the unfinished save is then given up, its content handed to
     * `rescue`, and the message says where it is – the next attempt finds nothing in the way.
     * A save that does go with what [target] holds is not given up along with one that does not:
     * it stays, and the next attempt completes it.
     * The write is completed through [target], the address the caller is about to write through,
     * also when the entry was recorded through another one.
     */
    fun finish(target: String) {
        val saves = ArrayList<Save>()
        val files = try {
            listing()
        } catch (e: IOException) {
            // There may be an unfinished save of this very document among them.
            throw IOException("The unfinished saves cannot be looked up right now (${reason(e)}), so nothing was written to this file", e)
        }
        for (journal in journals(files)) {
            val data = dataOf(journal)
            val entry = try {
                readEntry(journal)
            } catch (e: IOException) {
                // It may be about this very document, and nobody can tell.
                throw IOException("The record of an earlier unfinished save cannot be read right now (${reason(e)}), so nothing was written to this file", e)
            } ?: continue // damaged: [recover] sets its content aside
            if (!DocumentKey.same(entry.target, target)) continue
            val intact = try {
                isIntact(entry, data)
            } catch (e: IOException) {
                throw unfinished(e)
            }
            if (intact) saves += Save(journal.name.removeSuffix(JOURNAL), journal, data, entry)
        }
        if (saves.isEmpty()) return
        val ours = try {
            ofThePhotoIn(target, saves)
        } catch (e: Exception) {
            throw unfinished(e)
        }
        val others = saves.filter { it !in ours }
        if (others.isNotEmpty()) {
            val found = "An earlier save of this file was never finished, and " +
                if (ours.isEmpty()) "the file has been replaced with another one since. " else "it does not go with what the file holds now. "
            val kept = others.map { save ->
                val saved = runCatching { rescue(save.entry.name, save.data) }.getOrNull() ?: throw IOException(
                    found + "The copy from that save could not be set aside yet, so nothing was written to the file",
                )
                save.journal.delete()
                save.data.delete()
                saved.path
            }
            throw IOException(found + "The copy from that save was kept as ${kept.joinToString()}. Nothing was written this time; try again")
        }
        for (save in saves) {
            try {
                apply(target, save.data)
            } catch (e: Exception) {
                throw unfinished(e)
            }
        }
        // Only now that the last one is in: until then the earlier ones are what the document is
        // recognised by, should this be cut short between two of them.
        for (save in saves) {
            save.journal.delete()
            save.data.delete()
        }
    }

    private fun unfinished(cause: Exception): IOException =
        IOException("An earlier save of this file is still unfinished (${reason(cause)}), so nothing new was written to it", cause)

    private fun reason(e: Exception): String = e.message ?: e.javaClass.simpleName

    /** Completes every write that was interrupted, and removes leftovers of writes that never began. */
    fun recover(): List<Recovered> {
        // One look at the folder serves both for finding the saves and for clearing up after
        // them. With two, a first look that failed would find no save, and the second would then
        // clear every one of them away as a leftover.
        val files = try {
            listing()
        } catch (e: IOException) {
            return emptyList() // nothing is touched; [finish] refuses to write until the folder reads again
        }
        val results = ArrayList<Recovered>()
        val kept = HashSet<String>()
        // Documents with a save that could not be completed in this run. A later save of such a
        // document has to wait as well: completed now, it would be overwritten by the earlier one
        // the next time.
        val waiting = HashSet<String>()
        // Set once a record could not be read. Nobody knows which document it is about, so every
        // later save has to wait, as if it were about the same one.
        var blocked = false
        val saves = ArrayList<Save>()
        for (journal in journals(files)) {
            val id = journal.name.removeSuffix(JOURNAL)
            val data = dataOf(journal)
            if (!data.isFile) {
                journal.delete() // nothing left to write
                continue
            }
            val entry = try {
                readEntry(journal)
            } catch (e: IOException) {
                // Not damaged, as far as anybody can tell: it did not read this time. Kept as it is.
                kept += id
                blocked = true
                results += Recovered("$UNNAMED${id.take(8)}", Recovered.State.PENDING, "its record cannot be read right now")
                continue
            }
            if (blocked) {
                kept += id
                results += Recovered(entry?.name ?: "$UNNAMED${id.take(8)}", Recovered.State.PENDING, "the record of an earlier save cannot be read right now")
                continue
            }
            val intact = try {
                entry != null && isIntact(entry, data)
            } catch (e: IOException) {
                kept += id
                waiting += DocumentKey.of(entry!!.target)
                results += Recovered(entry.name, Recovered.State.PENDING, "its copy cannot be read right now")
                continue
            }
            if (entry == null || !intact) {
                // An entry appears only once it is complete (see [writeEntry]), so this one was
                // damaged later – or the content it stands for was – and its target may have been
                // cut short by the write. The content must not be written anywhere on the word of
                // such an entry, and it must not be thrown away either: it may be the only copy of
                // the photo that is whole, or nearly.
                val name = entry?.name ?: "$UNNAMED${id.take(8)}"
                val saved = runCatching { rescue(name, data) }.getOrNull()
                if (saved != null) {
                    journal.delete()
                    results += Recovered(name, Recovered.State.SALVAGED, saved.path)
                } else {
                    kept += id
                    results += Recovered(name, Recovered.State.PENDING, "its record cannot be read")
                }
                continue
            }
            saves += Save(id, journal, data, entry)
        }

        // Which of the unfinished saves of a document go with what it holds is asked once, before
        // the first of them changes it.
        val ofDocument = saves.groupBy { DocumentKey.of(it.entry.target) }
        val ours = HashMap<String, Set<Save>>()
        // Saves that are in the document now. Their entries go only when every save of that
        // document is settled: should this be cut short between two of them, the later one is
        // recognised by the earlier one's content, which is what the document then holds.
        val completed = ArrayList<Save>()
        for (save in saves) {
            val entry = save.entry
            val document = DocumentKey.of(entry.target)
            if (document in waiting) {
                kept += save.id // said already, for the earlier save of this document
                continue
            }
            // Hands the content over and drops the save; keeps both when there is nowhere to put it.
            fun setAside(state: Recovered.State, otherwise: String?) {
                val saved = runCatching { rescue(entry.name, save.data) }.getOrNull()
                if (saved != null) {
                    save.journal.delete()
                    results += Recovered(entry.name, state, saved.path)
                } else {
                    kept += save.id
                    waiting += document
                    results += Recovered(entry.name, Recovered.State.PENDING, otherwise)
                }
            }
            try {
                if (save in ours.getOrPut(document) { ofThePhotoIn(entry.target, ofDocument.getValue(document)) }) {
                    apply(entry.target, save.data)
                    completed += save
                    results += Recovered(entry.name, Recovered.State.FINISHED)
                } else {
                    setAside(Recovered.State.REPLACED, "the file has been replaced with another one and the copy could not be set aside yet")
                }
            } catch (e: Exception) {
                if (runCatching { sink.isGone(entry.target) }.getOrDefault(false)) {
                    setAside(Recovered.State.RESCUED, reason(e))
                } else {
                    // It cannot be reached today – the card is out, the provider is offline. That
                    // is no reason to give the save up: the copy stays where a later start finds it.
                    kept += save.id
                    waiting += document
                    results += Recovered(entry.name, Recovered.State.PENDING, reason(e))
                }
            }
        }
        for (save in completed) {
            if (DocumentKey.of(save.entry.target) in waiting) kept += save.id else save.journal.delete()
        }
        for (file in files) {
            val id = file.name.substringBefore('.')
            if (id !in kept && file.absolutePath !in live) file.delete()
        }
        return results
    }

    /**
     * The files in the journal folder right now; none when the folder does not exist yet. Throws
     * when it cannot be listed, which says nothing about what is in it.
     */
    private fun listing(): List<File> =
        dir.listFiles()?.toList() ?: if (dir.exists()) throw IOException("The folder of unfinished saves cannot be read") else emptyList()

    /**
     * Those of [saves], the unfinished saves of the document [target], oldest first, that are to
     * be completed over what it holds now; none when that is another file. The rest are of
     * another photo, and are to be set aside.
     *
     * It is the saves of one photo ([byPhoto]), the first one the document is recognised as. A
     * document cut short can be taken for two: for the photo whose save was interrupted, and for
     * what a later save found there and took for a photo of its own. That later one is made from
     * the part that was left, and must not go over the whole photo the earlier one brings back.
     *
     * A save recorded by an earlier version of the app does not say what it found. It is taken at
     * its word only while there is no other photo the document could hold: among the saves of
     * several, that would put its photo over another one that is known to be there.
     */
    private fun ofThePhotoIn(target: String, saves: List<Save>): Set<Save> {
        val photos = byPhoto(saves)
        val only = photos.singleOrNull()
        if (only != null && only.any { it.entry.replaces == null }) return only.toSet()
        return photos.firstOrNull { stillOurs(target, it) }.orEmpty().toSet()
    }

    /** [saves], the unfinished saves of one document, by the photo they are of; within a photo, and by the first save of each, in the order given. */
    private fun byPhoto(saves: List<Save>): List<List<Save>> {
        var photos = emptyList<List<Save>>()
        for (save in saves) {
            val (same, others) = photos.partition { photo -> photo.any { ofOnePhoto(it, save) } }
            photos = (others + listOf(same.flatten() + save)).sortedBy { saves.indexOf(it.first()) }
        }
        return photos
    }

    /**
     * True when the two unfinished saves of one document are known to be of the same photo. Those
     * made under one id are: the first is completed, or set aside, before the next one is made.
     * An earlier version of the app did not do so for a file of Documents that the next save
     * reached under its other id ([DocumentKey.oneId]), and another photo may have been put there
     * in between. Such saves are of one photo when both began from the same content, or one from
     * what the other was to leave.
     */
    private fun ofOnePhoto(one: Save, other: Save): Boolean {
        fun same(a: ByteArray?, b: ByteArray?) = a != null && b != null && a.contentEquals(b)
        val (a, b) = one.entry to other.entry
        return DocumentKey.asAddressed(a.target) == DocumentKey.asAddressed(b.target) ||
            same(a.replaces, b.replaces) || same(a.replaces, b.digest) || same(a.digest, b.replaces)
    }

    /**
     * True when the document [target] still holds what one of [saves], the unfinished saves of
     * one photo, found or left there (see [recognises]). With several of them it may be any: each
     * began from what the one before it left.
     */
    private fun stillOurs(target: String, saves: List<Save>): Boolean =
        saves.any { save -> sink.read(target) { recognises(it, save.data, save.entry.replaces) } }

    /** True when [data] is still, byte for byte, the content [entry] was recorded for. Throws when it cannot be read right now. */
    private fun isIntact(entry: Entry, data: File): Boolean =
        data.isFile && data.length() == entry.length && (entry.digest == null || ContentDigest.of(data).contentEquals(entry.digest))

    /** The journal entries, oldest first: of several unfinished writes to one document the latest is applied last. */
    private fun journals(files: List<File>): List<File> =
        files
            .filter { it.name.endsWith(JOURNAL) }
            .sortedWith(compareBy<File> { it.lastModified() }.thenBy { it.name })

    private fun dataOf(journal: File): File = File(dir, journal.name.removeSuffix(JOURNAL) + DATA)

    private fun apply(target: String, data: File) {
        sink.write(target, data)
        if (!sink.matches(target, data)) throw IOException("The file content differs after writing")
    }

    /** The entry appears under its final name only once it is complete on disk. */
    private fun writeEntry(journal: File, entry: Entry) {
        val temp = File(dir, journal.name + TEMP)
        val body = listOf(
            VERSION,
            entry.target,
            entry.length.toString(),
            entry.name.replace('\n', ' ').replace('\r', ' '),
            hex(checkNotNull(entry.digest)),
            hex(checkNotNull(entry.replaces)),
        ).joinToString("\n")
        temp.writeText(body + "\n" + checksum(body))
        sync(temp)
        if (!temp.renameTo(journal)) throw IOException("Cannot record the pending write")
    }

    /**
     * The entry in [journal]; null when it is damaged: not what [writeEntry] wrote, as its checksum
     * tells. Throws when the record cannot be read right now, which says nothing about its state.
     */
    private fun readEntry(journal: File): Entry? {
        val lines = journal.readText().split('\n')
        return when (lines[0]) {
            VERSION -> {
                if (lines.size != 7 || lines[6] != checksum(lines.subList(0, 6).joinToString("\n"))) return null
                Entry(lines[1], lines[3], lines[2].toLongOrNull() ?: return null, unhex(lines[4]) ?: return null, unhex(lines[5]) ?: return null)
            }
            // Without a checksum; exactly its four lines, so that a newer entry with a damaged
            // first line does not pass for one.
            LEGACY_VERSION -> if (lines.size == 4) Entry(lines[1], lines[3], lines[2].toLongOrNull() ?: return null, null, null) else null
            else -> null
        }
    }

    private fun sync(file: File) {
        RandomAccessFile(file, "rw").use { it.fd.sync() }
    }

    internal companion object {
        private const val VERSION = "2"
        private const val LEGACY_VERSION = "1"

        /**
         * True when [current], what a document holds now, is something a save of the content
         * [data] may be completed over: the content that save found there ([replaces], its
         * [ContentDigest]; null when the save does not say), or the beginning of [data] up to
         * wherever writing it stopped – all of it, when only the record of its completion is
         * missing. Anything else is another file.
         */
        fun recognises(current: InputStream, data: File, replaces: ByteArray?): Boolean {
            val digest = MessageDigest.getInstance("SHA-256")
            val now = ByteArray(BUFFER)
            val saved = ByteArray(BUFFER)
            var beginsTheSame = true
            data.inputStream().buffered().use { content ->
                while (true) {
                    val n = ExactRead.readFully(current, now)
                    if (n == 0) break
                    digest.update(now, 0, n)
                    if (!beginsTheSame) continue
                    beginsTheSame = ExactRead.readFully(content, saved, n) == n && (0 until n).all { now[it] == saved[it] }
                }
            }
            return beginsTheSame || (replaces != null && digest.digest().contentEquals(replaces))
        }

        private fun checksum(text: String): String = hex(MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)))

        private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

        private fun unhex(text: String): ByteArray? {
            if (text.length % 2 != 0 || text.any { Character.digit(it, 16) < 0 }) return null
            return ByteArray(text.length / 2) { text.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
        }

        private const val BUFFER = 64 * 1024
        private const val WORK = ".work"
        private const val DATA = ".data"
        private const val JOURNAL = ".journal"
        private const val TEMP = ".tmp"

        /** What the content of an entry that cannot be read is called when it is handed to `rescue`. */
        private const val UNNAMED = "unfinished-save-"

        /** Files of writes in progress in this process; [recover] must not mistake them for leftovers. */
        private val live: MutableSet<String> = Collections.synchronizedSet(HashSet())
    }
}
