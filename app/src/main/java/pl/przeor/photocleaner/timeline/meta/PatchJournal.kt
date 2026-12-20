package pl.przeor.photocleaner.timeline.meta

import pl.przeor.photocleaner.di.ContentSample
import pl.przeor.photocleaner.di.DocumentKey
import pl.przeor.photocleaner.timeline.io.ReplaceJournal.Recovered
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.CheckedInputStream
import java.util.zip.CheckedOutputStream

/**
 * Makes a write that changes a file where it is survive being cut short.
 *
 * Such a write changes a handful of ranges: the date fields of a photo, the headers of a video.
 * Cut short between two of them it leaves a file that says two things at once – the new time of
 * day with the old zone, say. Before the first byte is written the ranges are therefore recorded
 * in [dir], with what they held and what they are to hold. The record is removed once the write
 * has been read back, or once it has been taken back after a failure. A record that is still there
 * later – the process was killed, the storage went away – is settled by [recover] on the next
 * start, and by [finish] before anything else is written to that file:
 *
 *  - every range holds the old bytes: nothing was written, there is nothing to do;
 *  - every range holds the new bytes: the write is complete, and stays;
 *  - some of each: the old bytes are put back, so the file is as it was;
 *  - anything else: the file was changed by someone else since, and is left alone.
 *
 * The ranges alone do not say that the file is still the one that was written to: another photo
 * from the same camera has its date in the same place, and a date that mixes the digits of the
 * old and the new one would pass for "some of each". The record therefore also holds the size of
 * the file and a sample of what the write does not touch ([ContentSample]); a file that differs
 * in either is another file, and is left alone like one that was changed.
 *
 * Undoing a write goes through here as well: it is the same kind of write, with old and new swapped.
 *
 * A document is known by what it is, not by the address it was written through (see [DocumentKey]).
 *
 * A record is dropped unsettled only when [isGone] says its document is known to be gone. A
 * document that cannot be opened today – the SD card is out, the provider offline – is back
 * tomorrow, still half-written, and the record is the only thing that says what to put back. The
 * same holds for a record that does not read today: it is kept, and nothing is written to any
 * document meanwhile, because it may be about that one.
 */
class PatchJournal(private val dir: File, private val isGone: (target: String) -> Boolean = { false }) {

    /** [identity] is null in a record of an earlier version of the app, which is then settled by its ranges alone. */
    private class Entry(val target: String, val name: String, val patches: List<BytePatch>, val identity: Identity?)

    /** What a file is recognised by besides the ranges of the write: its size, and a sample of the rest of it. */
    private class Identity(val size: Long, val sample: ByteArray) {
        fun holdsFor(file: RandomAccessTarget, patches: List<BytePatch>): Boolean =
            file.size() == size && sampleOf(file, patches).contentEquals(sample)
    }

    /** A [PatchApplier] that writes to the document [target] (called [name] in messages) with a record in this journal. */
    fun applier(target: String, name: String): PatchApplier =
        PatchApplier { file, patches, verify -> apply(file, target, name, patches, verify) }

    /**
     * Writes [patches] into [file] and has [verify] read the result back. When that fails the file
     * is put back as it was and the failure is passed on; when even that is not possible the record
     * stays, and the failure says so.
     */
    fun apply(file: RandomAccessTarget, target: String, name: String, patches: List<BytePatch>, verify: () -> Unit) {
        if (patches.isEmpty()) {
            verify()
            return
        }
        val record = record(Entry(target, name, patches, Identity(file.size(), sampleOf(file, patches))))
        try {
            BytePatch.write(file, patches)
            verify()
        } catch (e: Exception) {
            val takenBack = try {
                BytePatch.takeBack(file, patches)
                true
            } catch (_: Exception) {
                false
            }
            if (takenBack) {
                record.delete()
                throw e
            }
            throw IOException(
                "Writing was interrupted (${e.message ?: e.javaClass.simpleName}) and the file could not be put back yet. " +
                    "That is done when the app starts again.",
                e,
            )
        }
        // A record that outlives its write is found complete by [finish] before the next write to
        // this file, which removes it then, or refuses that write while it cannot.
        record.delete()
    }

    /**
     * Settles what an earlier write left unfinished in [target]. Call it before writing to that
     * document; it throws, and the record stays, when the file cannot be put right just now.
     * [open] gives read/write access to the document.
     */
    fun finish(target: String, open: () -> RandomAccessTarget) {
        val records = try {
            records(listing())
        } catch (e: IOException) {
            // There may be an unfinished change of this very document among them.
            throw IOException("The unfinished changes cannot be looked up right now (${reason(e)}), so nothing was written to this file", e)
        }
        for (record in records) {
            val entry = try {
                read(record)
            } catch (e: IOException) {
                // It may be about this very document, and nobody can tell.
                throw IOException("The record of an earlier unfinished change cannot be read right now (${reason(e)}), so nothing was written to this file", e)
            } ?: continue // damaged, so it names no file: [recover] sets it aside
            if (!DocumentKey.same(entry.target, target)) continue
            try {
                open().use { settle(it, entry) }
            } catch (e: Exception) {
                if (!gone(target)) {
                    throw IOException("An earlier change of this file is still unfinished (${reason(e)}), so nothing new was written to it", e)
                }
                // The document is gone, and with it what the record was about.
            }
            // While the record is there the next start settles it once more, over whatever is
            // written now: a later date made of digits of its old and new one looks half-written to it.
            if (!record.delete() && record.exists()) {
                throw IOException("An earlier change of this file was settled, but its record cannot be removed, so nothing new was written to it")
            }
        }
    }

    /** Settles every write that was cut short; returns what the user should know about. [open] gives read/write access to a document. */
    fun recover(open: (target: String) -> RandomAccessTarget): List<Recovered> {
        val results = ArrayList<Recovered>()
        // Documents with a write that could not be settled in this run. An earlier write to such a
        // document has to wait as well: it can only be judged once the later one is out of the way.
        val waiting = HashSet<String>()
        val setAside = ArrayList<File>()
        val files = try {
            listing()
        } catch (e: IOException) {
            return results // nothing is touched; [finish] refuses to write until the folder reads again
        }
        for (record in records(files)) {
            val entry = try {
                read(record)
            } catch (e: IOException) {
                // Not damaged, as far as anybody can tell: it did not read this time. It stays, and
                // so do all the earlier ones: any of them may be about the same document.
                results += Recovered(UNREAD, Recovered.State.PENDING, "its record cannot be read right now")
                break
            }
            if (entry == null) {
                // Damaged: it cannot say what to put back, or where. Some file may hold a date
                // that was cut short because of it, so the user hears of it, once, and what is
                // left of the record is kept out of the way instead of removed.
                val aside = File(dir, record.name + DAMAGED)
                if (record.renameTo(aside)) setAside += aside
                results += Recovered(DAMAGED_RECORD, Recovered.State.DAMAGED)
                continue
            }
            val document = DocumentKey.of(entry.target)
            if (document in waiting) continue // said already, for the later write to this document
            try {
                open(entry.target).use { settle(it, entry) }?.let { results += Recovered(entry.name, it) }
            } catch (e: Exception) {
                if (!gone(entry.target)) {
                    waiting += document
                    results += Recovered(entry.name, Recovered.State.PENDING, reason(e))
                    continue
                }
                // The document is gone, and with it what the record was about.
            }
            record.delete()
        }
        files.filter { it.name.endsWith(TEMP) }.forEach { it.delete() } // records that were never finished
        // Of the damaged ones only the latest are kept: nothing ever reads them again.
        (files.filter { it.name.endsWith(DAMAGED) } + setAside).sortedByDescending { it.name }.drop(MAX_DAMAGED).forEach { it.delete() }
        return results
    }

    private fun gone(target: String): Boolean = runCatching { isGone(target) }.getOrDefault(false)

    private fun reason(e: Exception): String = e.message ?: e.javaClass.simpleName

    /** What had to be done to [file]; null when it needed nothing. */
    private fun settle(file: RandomAccessTarget, entry: Entry): Recovered.State? = when (BytePatch.stateOf(file, entry.patches)) {
        BytePatch.State.NOT_WRITTEN, BytePatch.State.WRITTEN -> null
        // Another file under this address is none of this record's business, whatever its ranges hold.
        BytePatch.State.PARTLY_WRITTEN -> if (entry.identity?.holdsFor(file, entry.patches) == false) {
            Recovered.State.CHANGED
        } else {
            BytePatch.takeBack(file, entry.patches)
            Recovered.State.REVERTED
        }
        BytePatch.State.CHANGED -> Recovered.State.CHANGED
    }

    /**
     * What is in the folder, looked up once. Nothing when the folder does not exist yet; throws
     * when it cannot be listed, which says nothing about what is in it.
     */
    private fun listing(): List<File> =
        dir.listFiles()?.toList() ?: if (dir.exists()) throw IOException("The folder of unfinished changes cannot be read") else emptyList()

    /** The records among [files], newest first: of two writes to one file the later one is taken back first. */
    private fun records(files: List<File>): List<File> = files.filter { it.name.endsWith(RECORD) }.sortedByDescending { it.name }

    /** The record appears under its final name only once it is complete on disk. */
    private fun record(entry: Entry): File {
        if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) throw IOException("Cannot create the folder for unfinished writes")
        val record = File(dir, String.format(Locale.ROOT, "%013d-%s%s", System.currentTimeMillis(), UUID.randomUUID().toString().take(8), RECORD))
        val temp = File(dir, record.name + TEMP)
        try {
            FileOutputStream(temp).use { out ->
                write(out, entry)
                out.fd.sync()
            }
            if (!temp.renameTo(record)) throw IOException("Cannot record the write")
        } finally {
            temp.delete()
        }
        return record
    }

    /**
     * The entry in [record]; null when it is damaged: not what was written, as its checksum
     * tells. Throws when the record cannot be read right now, which says nothing about its state.
     */
    private fun read(record: File): Entry? = read(record.readBytes().inputStream())

    internal companion object {
        private const val MAGIC = 0x50544A50 // "PTJP"
        private const val FORMAT = 2

        /** Records without an [Identity], written by an earlier version of the app. */
        private const val FORMAT_WITHOUT_IDENTITY = 1
        private const val MAX_SAMPLE = 64
        private const val RECORD = ".patch"
        private const val TEMP = ".tmp"

        /** Put behind the name of a damaged record that was set aside; [MAX_DAMAGED] of them are kept. */
        private const val DAMAGED = ".damaged"
        private const val MAX_DAMAGED = 20
        private const val MAX_TEXT = 1 shl 16
        private const val MAX_PATCHES = 100_000
        private const val MAX_PATCH_BYTES = 64 * 1024 * 1024

        /** What a file is called whose name is in a record that cannot be read. */
        private const val UNREAD = "a file whose record cannot be read"

        /** What a file is called whose name was in a record that is damaged. */
        private const val DAMAGED_RECORD = "a file whose record is damaged"

        private fun write(out: OutputStream, entry: Entry) {
            val checked = CheckedOutputStream(out, CRC32())
            val data = DataOutputStream(BufferedOutputStream(checked))
            data.writeInt(MAGIC)
            data.writeInt(FORMAT)
            data.writeText(entry.target)
            data.writeText(entry.name)
            data.writeInt(entry.patches.size)
            for (patch in entry.patches) {
                data.writeLong(patch.offset)
                data.writeInt(patch.old.size)
                data.write(patch.old)
                data.write(patch.new)
            }
            val identity = checkNotNull(entry.identity)
            data.writeLong(identity.size)
            data.writeInt(identity.sample.size)
            data.write(identity.sample)
            data.flush()
            DataOutputStream(out).apply { writeLong(checked.checksum.value) }.flush()
        }

        /** Null when the data is not a complete, undamaged record. */
        private fun read(input: InputStream): Entry? = try {
            val checked = CheckedInputStream(BufferedInputStream(input), CRC32())
            val data = DataInputStream(checked)
            val format = if (data.readInt() == MAGIC) data.readInt() else -1
            if (format != FORMAT && format != FORMAT_WITHOUT_IDENTITY) {
                null
            } else {
                val target = data.readText()
                val name = data.readText()
                val count = data.readInt()
                if (count < 0 || count > MAX_PATCHES) throw IOException("Implausible number of ranges")
                var total = 0L
                val patches = ArrayList<BytePatch>(minOf(count, 256))
                repeat(count) {
                    val offset = data.readLong()
                    val length = data.readInt()
                    total += length
                    if (offset < 0 || length < 0 || total > MAX_PATCH_BYTES) throw IOException("Implausible range")
                    val old = ByteArray(length).also { data.readFully(it) }
                    val new = ByteArray(length).also { data.readFully(it) }
                    patches += BytePatch(offset, old, new)
                }
                val identity = if (format == FORMAT) {
                    val size = data.readLong()
                    val length = data.readInt()
                    if (size < 0 || length < 0 || length > MAX_SAMPLE) throw IOException("Implausible identity")
                    Identity(size, ByteArray(length).also { data.readFully(it) })
                } else {
                    null
                }
                val computed = checked.checksum.value
                if (data.readLong() == computed) Entry(target, name, patches, identity) else null
            }
        } catch (e: IOException) {
            null
        } catch (e: RuntimeException) {
            null
        }

        /** The sample of [file] that a write of [patches] leaves as it is. */
        private fun sampleOf(file: RandomAccessTarget, patches: List<BytePatch>): ByteArray =
            ContentSample.of(file.size(), patches.map { it.offset until it.offset + it.new.size }) { position, size ->
                Mp4Atoms.readBytes(file, position, size)
            }

        private fun DataOutputStream.writeText(text: String) {
            val bytes = text.toByteArray(Charsets.UTF_8)
            writeInt(bytes.size)
            write(bytes)
        }

        private fun DataInputStream.readText(): String {
            val length = readInt()
            if (length < 0 || length > MAX_TEXT) throw IOException("Implausible text length")
            return ByteArray(length).also { readFully(it) }.toString(Charsets.UTF_8)
        }
    }
}
