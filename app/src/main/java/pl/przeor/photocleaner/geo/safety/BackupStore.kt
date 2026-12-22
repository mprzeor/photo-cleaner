package pl.przeor.photocleaner.geo.safety

import pl.przeor.photocleaner.timeline.io.ContentDigest
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.Locale
import java.util.Properties
import java.util.UUID

/** Thrown when a safety copy is no longer what was put away when it was made, so nothing may be restored from it. */
class DamagedBackupException(name: String) : IOException("The safety copy of $name is damaged")

/**
 * Keeps, on disk, what is needed to put a file back as it was before Geo wrote to it. The
 * state of an entry is the set of files it has, so it survives the process being killed at any
 * point:
 *
 *  1. **opened** – only a record of which file is about to be written. Nothing was touched.
 *  2. **staged** – the backup is being written, or is written but the file is still untouched.
 *  3. **armed** – the backup is complete and durable. Only now may the file be written to; an
 *     armed entry found later (see [interrupted]) means a write that never finished and must be
 *     rolled back.
 *  4. **committed** – the write was verified. The entry stays only so that the write can be undone
 *     and is dropped by the next commit or by [sweep].
 *
 * Beside the backup an entry keeps what the write is to leave in the file ([stageResult]): with
 * both at hand, a file can be told from another one that was put in its place meanwhile. When the
 * entry is armed, the size and a checksum of both are put down (the seal), so that damage to
 * either shows before anything is restored from them ([condition], [verify]). An entry says in
 * its record that it has a seal: one that has lost it is damaged, and is not taken for an entry
 * of an earlier version of the app, which had none.
 *
 * An entry that can neither be used nor safely thrown away is put in [quarantine]: it stays on
 * disk, and is no longer an unfinished write.
 *
 * An armed entry whose backup has gone missing is an unfinished write still: its file may be
 * half-written, and what is kept beside the backup may be all that can make it whole. It is told
 * from an entry that is being removed by how an entry is removed ([discard]): the backup is not
 * deleted but put back under the name it was staged with, in one step, before anything else goes,
 * and it goes last. It is told from an entry that was never armed by the same name: what the write
 * is to leave is kept only once the backup is staged.
 * Earlier versions of the app deleted it, so of their entries nobody can tell which of the two
 * it is ([Entry.lossIsCertain]). Such an entry counts as an unfinished write too, but what it
 * was to leave in the file must neither be written there nor be shown to anybody.
 */
class BackupStore(private val dir: File) {

    enum class Kind {
        /** The backup is a copy of the whole original file. */
        WHOLE_FILE,

        /** The backup is a saved [pl.przeor.photocleaner.geo.meta.FilePatch] holding the original bytes of the ranges that were changed. */
        PATCH,
    }

    class Entry internal constructor(
        private val dir: File,
        val id: String,
        /** What the backup belongs to, as the caller named it (the document URI in the app). */
        val target: String,
        /** The file name, for messages. */
        val name: String,
        val kind: Kind,
        /** True for an entry of an earlier version of the app, which put nothing down about its backup: it needs no seal. */
        val isLegacy: Boolean,
        /**
         * What it means that an armed entry has no backup. True: the backup was lost, and the
         * write is unfinished. False for an entry of a version of the app that deleted the
         * backup first when it removed an entry: the app may as well have been closed at that
         * moment, with the write settled – taken back, even – and nothing left to do.
         */
        val lossIsCertain: Boolean,
    ) {
        /** The backup itself; exists from the moment the entry is armed. */
        val data: File get() = File(dir, "$id.data")

        /** What the write is to leave in the file, in the form of the backup: the whole new content, or the patch. Absent in an entry of an earlier version of the app. */
        val result: File get() = File(dir, "$id.new")
        internal val staged: File get() = File(dir, "$id.part")
        internal val seal: File get() = File(dir, "$id.seal")
        internal val record: File get() = File(dir, "$id.meta")
        internal val commitMark: File get() = File(dir, "$id.done")
        internal val hold: File get() = File(dir, "$id.held")

        val isArmed: Boolean get() = data.exists()

        /**
         * A mark is a regular file, for everything that asks – here, [commit], [pending] and
         * [sweep] alike. Whatever else sits under that name is a mark that could not be put down,
         * and its write is not verified.
         */
        val isCommitted: Boolean get() = commitMark.isFile
        val isQuarantined: Boolean get() = hold.isFile
    }

    /**
     * What a patched file is recognised by besides the ranges of the patch: a sample of what
     * neither the patch nor its inverse writes in the first [length] bytes, which the file has
     * all the way through the write. [limit] is the largest size the file has on that way, and
     * [ranges] are the bytes left out of the sample. The store keeps it; it does not look at files.
     */
    class Identity(val length: Long, val limit: Long, val ranges: List<LongRange>, val sample: ByteArray)

    /** Whether the backup of an entry ([data]) and what is kept beside it ([result]) are still what was put down. */
    class Condition(val data: Boolean, val result: Boolean)

    /** The unfinished writes, as one look at the folder finds them. */
    class Pending internal constructor(
        /** Oldest first. */
        val entries: List<Entry>,
        /** The ids of those whose record could not be read right now: each may be about any file. */
        val unread: List<String>,
    )

    /** Records that [target] is about to be written. */
    fun open(target: String, name: String, kind: Kind): Entry {
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Cannot create the folder for safety copies")
        val id = String.format(Locale.ROOT, "%013d-%s", System.currentTimeMillis(), UUID.randomUUID().toString().take(8))
        val entry = Entry(dir, id, target, name, kind, isLegacy = false, lossIsCertain = true)
        val properties = Properties().apply {
            setProperty(KEY_FORMAT, FORMAT.toString())
            setProperty(KEY_TARGET, target)
            setProperty(KEY_NAME, name)
            setProperty(KEY_KIND, kind.name)
        }
        val temp = File(dir, "${entry.id}.meta.part")
        writeDurably(temp) { properties.store(it, null) }
        if (!temp.renameTo(entry.record)) throw IOException("Cannot record the safety copy")
        return entry
    }

    /** Writes the backup of [entry] and makes it durable; the file it protects must still be untouched. Returns the written file. */
    fun stage(entry: Entry, write: (OutputStream) -> Unit): File {
        writeDurably(entry.staged, write)
        return entry.staged
    }

    /**
     * Keeps, beside the backup of [entry], what the write is going to leave in the file; the file
     * must still be untouched. The backup has to be staged by then: this without a backup is what
     * an armed entry looks like that has lost it ([Listing.wasArmed]). Returns the written file.
     */
    fun stageResult(entry: Entry, write: (OutputStream) -> Unit): File {
        writeDurably(entry.result, write)
        return entry.result
    }

    /**
     * Declares the staged backup complete. From here on the protected file may be written to.
     * What the backup holds, and what is kept beside it, is put down first (see [verify]), and
     * with it [identity], when the caller has one.
     */
    fun arm(entry: Entry, identity: Identity? = null) {
        val seal = Properties().apply {
            setProperty(KEY_DATA_SIZE, entry.staged.length().toString())
            setProperty(KEY_DATA_DIGEST, digestOf(entry.staged))
            if (entry.result.isFile) {
                setProperty(KEY_RESULT_SIZE, entry.result.length().toString())
                setProperty(KEY_RESULT_DIGEST, digestOf(entry.result))
            }
            if (identity != null) put(identity)
        }
        writeDurably(entry.seal) { seal.store(it, null) }
        if (!entry.staged.renameTo(entry.data)) throw IOException("Cannot finish the safety copy")
    }

    /**
     * Throws [DamagedBackupException] when the backup of [entry], or what is kept beside it, is no
     * longer what was put down when the entry was armed: it was cut short, or changed, in the
     * app's storage – or the seal that says what was put down is gone. Nothing must be restored
     * from such an entry: a damaged copy written over the file would read back as a restore that
     * worked. A file that cannot be read right now is not thereby damaged: that failure passes
     * through as it is.
     */
    fun verify(entry: Entry) {
        val condition = condition(entry)
        if (!condition.data || !condition.result) throw DamagedBackupException(entry.name)
    }

    /**
     * Which of the two things [entry] keeps are still what was put down. They are judged each on
     * its own: when one is damaged the other may be the only whole copy there is. Without a seal
     * that can be read nothing is vouched for – except in an entry of an earlier version of the
     * app, which never had one and passes.
     */
    fun condition(entry: Entry): Condition {
        val seal = try {
            sealOf(entry)
        } catch (e: DamagedBackupException) {
            return Condition(data = false, result = false)
        }
        if (seal == null) return Condition(data = entry.isLegacy, result = entry.isLegacy)
        val resultSize = seal.getProperty(KEY_RESULT_SIZE)
        return Condition(
            data = holds(entry.data, seal.getProperty(KEY_DATA_SIZE), seal.getProperty(KEY_DATA_DIGEST)),
            // Something beside the backup that the seal knows nothing of is not what was put there.
            result = (resultSize == null && !entry.result.exists()) || holds(entry.result, resultSize, seal.getProperty(KEY_RESULT_DIGEST)),
        )
    }

    /**
     * The identity put down when [entry] was armed; null when there was none. Throws
     * [DamagedBackupException] when it can no longer be made out.
     */
    fun identity(entry: Entry): Identity? {
        val seal = sealOf(entry) ?: return null
        val sample = seal.getProperty(KEY_IDENTITY_SAMPLE) ?: return null
        try {
            return Identity(
                length = seal.getProperty(KEY_IDENTITY_LENGTH).toLong(),
                limit = seal.getProperty(KEY_IDENTITY_LIMIT).toLong(),
                ranges = seal.getProperty(KEY_IDENTITY_RANGES).split(',').filter { it.isNotEmpty() }.map {
                    it.substringBefore('-').toLong()..it.substringAfter('-').toLong()
                },
                sample = sample.chunked(2).map { it.toInt(16).toByte() }.toByteArray(),
            )
        } catch (e: RuntimeException) {
            throw DamagedBackupException(entry.name)
        }
    }

    /** The seal of [entry]; null when it has none. Throws [DamagedBackupException] when it makes no sense, and passes on a failure to read it. */
    private fun sealOf(entry: Entry): Properties? {
        if (!entry.seal.exists()) return null
        return try {
            Properties().apply { entry.seal.inputStream().use(::load) }
        } catch (e: IllegalArgumentException) {
            throw DamagedBackupException(entry.name)
        }
    }

    private fun holds(file: File, size: String?, digest: String?): Boolean =
        size != null && digest != null && file.isFile && file.length() == size.toLongOrNull() && digestOf(file) == digest

    private fun digestOf(file: File): String = hex(ContentDigest.of(file))

    private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    /**
     * The write was verified: keeps [entry] for an undo and drops the entries of earlier verified
     * writes. Throws when the mark cannot be put down (the storage is full): the entry then still
     * counts as an unfinished write, so the caller has to take the write back.
     */
    fun commit(entry: Entry) {
        entry.commitMark.createNewFile()
        if (!entry.isCommitted) throw IOException("Cannot record that the write is complete")
        val listing = try {
            listing()
        } catch (e: IOException) {
            return // the undo copies of earlier writes go with the next sweep
        }
        listing.ids.filter { it != entry.id && listing.isCommitted(it) }.forEach(::discard)
    }

    /**
     * Makes a committed entry count as an unfinished write again; done before its file is
     * restored, in case that is interrupted. [identity], when there is one, takes the place of
     * the one put down when the entry was armed: from here on the file is recognised by what it
     * holds now, at the start of the undo, and not by what it held before the write.
     */
    fun reopen(entry: Entry, identity: Identity? = null) {
        val seal = if (identity != null) sealOf(entry) else null
        if (seal != null && identity != null) {
            // Under another name first: the seal is either the old one or the new one, never half of each.
            val temp = File(dir, "${entry.id}.seal.part")
            writeDurably(temp) { seal.apply { put(identity) }.store(it, null) }
            if (!temp.renameTo(entry.seal)) throw IOException("Cannot reopen the safety copy")
        }
        if (entry.commitMark.exists() && !entry.commitMark.delete()) throw IOException("Cannot reopen the safety copy")
    }

    private fun Properties.put(identity: Identity) {
        setProperty(KEY_IDENTITY_LENGTH, identity.length.toString())
        setProperty(KEY_IDENTITY_LIMIT, identity.limit.toString())
        setProperty(KEY_IDENTITY_RANGES, identity.ranges.joinToString(",") { "${it.first}-${it.last}" })
        setProperty(KEY_IDENTITY_SAMPLE, hex(identity.sample))
    }

    /**
     * Removes [entry]. False, and everything but the backup stays, when the backup cannot be
     * removed: an entry that kept its backup and lost its mark would read as an unfinished write,
     * and one that lost its seal as one of an earlier version of the app that needs no checking.
     * False as well for an entry without a backup whose seal cannot be removed, or that cannot
     * be marked as being removed: it reads as an unfinished write as much as before.
     */
    fun discard(entry: Entry): Boolean = discard(entry.id)

    private fun discard(id: String): Boolean {
        // Disarmed first, and in one step: the backup goes back under the name it was staged
        // with. Deleted outright it would leave behind, until the rest was gone as well, just
        // what an entry looks like that has lost its backup ([Listing.wasArmed]) – and a kill at
        // that moment would have the next start settle, once more, a write that was settled.
        val data = File(dir, "$id.data")
        val disarmed = File(dir, "$id.part")
        if (data.exists() && !data.renameTo(disarmed)) return false
        // An entry that had lost its backup has none to put there. An empty file stands in for
        // it, or this entry would look like that loss until its last file is gone.
        val seal = File(dir, "$id.seal")
        val standsIn = !disarmed.exists() && (seal.exists() || File(dir, "$id.new").exists())
        if (standsIn && !created(disarmed)) return false
        // Then the seal. While it will not go the rest stays too: the disarmed backup beside it
        // is what says that this was no loss. An entry that had lost its backup is with its seal
        // the unfinished write it was: it has not been removed, and the caller is told.
        if (seal.exists() && !seal.delete()) {
            if (standsIn) disarmed.delete()
            return disarmed.exists()
        }
        for (part in PARTS) File(dir, "$id.$part").delete()
        // Last, and not before everything else is gone: something that would not go is not to be
        // taken for what is left of an unfinished write. The next sweep tries it again.
        if (PARTS.none { File(dir, "$id.$it").exists() }) disarmed.delete()
        return true
    }

    private fun created(file: File): Boolean = try {
        file.createNewFile()
    } catch (e: IOException) {
        false
    }

    /**
     * Takes [entry] out of the unfinished writes without deleting any of it: for a backup that
     * cannot be used as things are – its file is no longer recognised, or a part of it is
     * damaged – and that may still be all there is to put that file right by other means. The
     * newest [MAX_QUARANTINED] of them are kept, and every one that has lost its backup (see
     * [sweep]). False when that could not be put down; the entry then stays an unfinished write.
     */
    fun quarantine(entry: Entry): Boolean = try {
        entry.hold.createNewFile()
        entry.isQuarantined
    } catch (e: IOException) {
        false
    }

    /**
     * Entries whose file may have been left half-written, oldest first. Throws when the folder,
     * or the record of one of them, cannot be read right now: there may then be an unfinished
     * write to any file, and nobody can tell.
     */
    fun interrupted(): List<Entry> {
        val pending = pending()
        if (pending.unread.isNotEmpty()) throw IOException("The record of an unfinished write cannot be read right now")
        return pending.entries
    }

    /**
     * As [interrupted], but tells the entries whose record cannot be read right now apart instead
     * of throwing. Throws when the folder cannot be listed. An entry whose record is damaged for
     * good, or gone, is in neither list: see [unreadable].
     */
    fun pending(): Pending {
        val listing = listing()
        val entries = ArrayList<Entry>()
        val unread = ArrayList<String>()
        for (id in listing.ids.sorted()) {
            if (!listing.isUnfinished(id) || !listing.has(id, "meta")) continue
            try {
                read(File(dir, "$id.meta"))?.let { entries += it }
            } catch (e: IOException) {
                unread += id
            }
        }
        return Pending(entries, unread)
    }

    /**
     * Deletes everything that no longer protects a file: undo copies of verified writes and
     * leftovers of writes that never began. A complete backup without a commit mark is never among
     * them, whether or not its record can be read just now (see [unreadable]) – and neither is
     * what is left of an entry that lost its backup while its write was unfinished. That is
     * decided from one look at the folder and without reading a record: one that reads on one
     * attempt and not on the next cannot make a backup look unneeded. Of the entries in
     * [quarantine] the newest stay. One that has lost its backup stays however old it is, and
     * takes no place from the others: what the write was to leave may be the only whole copy of
     * its photo.
     */
    fun sweep() {
        val listing = try {
            listing()
        } catch (e: IOException) {
            return
        }
        val (withoutBackup, others) = listing.ids
            .filter { listing.wasArmed(it) && listing.isQuarantined(it) && !listing.isCommitted(it) }
            .partition { !listing.has(it, "data") && listing.has(it, "new") }
        val quarantined = withoutBackup.toSet() + others.sortedDescending().take(MAX_QUARANTINED)
        for (id in listing.ids) {
            if (listing.isUnfinished(id) || id in quarantined) continue // protects a file, or is all that is left of one
            // The backup is taken out first, as in [discard]. A verified write whose mark went
            // before it would read as an unfinished one if the app were killed in between, and be
            // taken back on the next start. So the mark also stays when the backup will not go.
            if (!discard(id)) continue
            // Where something would not go the disarmed backup is still there (see [discard]),
            // and stays: without it the rest would have the look of an entry that lost its backup.
            if (File(dir, "$id.part").exists()) continue
            // And whatever else was found under that id: a record or a seal cut short in the writing.
            listing.parts(id).forEach { it.delete() }
        }
    }

    /**
     * How many unfinished writes have a record that cannot be read or is gone, so that nobody can
     * tell which file they are about. That file may be half-written, and the backup – or, when
     * that is gone, what is kept beside it – may be the only whole copy of it, so it is kept: a
     * record that failed to load once (the storage was busy, the read failed) may load the next
     * time.
     */
    fun unreadable(): Int {
        val listing = try {
            listing()
        } catch (e: IOException) {
            return 0
        }
        return listing.ids.count { id ->
            listing.isUnfinished(id) && try {
                read(File(dir, "$id.meta")) == null
            } catch (e: IOException) {
                true
            }
        }
    }

    /** One look at the folder: everything decided from it is decided from the same set of files. */
    private class Listing(files: List<File>) {
        private val byId = files.groupBy { it.name.substringBefore('.') }
        private val names = files.map { it.name }.toSet()

        // See [Entry.isCommitted]: only a regular file is a mark.
        private val marks = files.filter { (it.name.endsWith(".done") || it.name.endsWith(".held")) && it.isFile }.map { it.name }.toSet()

        val ids: Set<String> get() = byId.keys

        fun parts(id: String): List<File> = byId[id].orEmpty()
        fun has(id: String, part: String): Boolean = "$id.$part" in names

        /**
         * The entry was armed, so its file may have been written to. Its backup is there – or
         * is gone, and nothing says that it was not armed yet or that the backup was taken away
         * on purpose: it is not under its staged name, where it is until then and where [discard]
         * puts it first. What was to be left in the file is enough to go by, since it is never
         * there without the backup under either name, and it may be the only whole photo there
         * is. That holds with the seal gone too, and with the record: nobody can tell then which
         * file it was about, but it is not to be thrown away for that. Without it the seal says
         * that the entry was armed, and the record which file to look at. A seal with nothing
         * else beside it is of no use to anybody, and a record alone is of a write that never
         * began.
         */
        fun wasArmed(id: String): Boolean =
            has(id, "data") || (!has(id, "part") && (has(id, "new") || (has(id, "seal") && has(id, "meta"))))
        fun isCommitted(id: String): Boolean = "$id.done" in marks
        fun isQuarantined(id: String): Boolean = "$id.held" in marks

        /** An entry that was armed, of a write that was neither verified nor given up: its file may be half-written. */
        fun isUnfinished(id: String): Boolean = wasArmed(id) && !isCommitted(id) && !isQuarantined(id)
    }

    /** Nothing when the folder does not exist yet; throws when it cannot be listed, which says nothing about what is in it. */
    private fun listing(): Listing =
        Listing(dir.listFiles()?.toList() ?: if (dir.exists()) throw IOException("The folder of safety copies cannot be read") else emptyList())

    /**
     * The entry [record] describes; null when the record is damaged for good and cannot say which
     * file its backup belongs to. Throws when it cannot be read right now, which says nothing
     * about what is in it.
     */
    private fun read(record: File): Entry? {
        try {
            val properties = Properties().apply { record.inputStream().use(::load) }
            val format = properties.getProperty(KEY_FORMAT)
            return Entry(
                dir = dir,
                id = record.name.removeSuffix(".meta"),
                target = properties.getProperty(KEY_TARGET) ?: return null,
                name = properties.getProperty(KEY_NAME) ?: return null,
                kind = Kind.valueOf(properties.getProperty(KEY_KIND) ?: return null),
                isLegacy = format == null,
                lossIsCertain = (format?.toIntOrNull() ?: 0) >= FORMAT_DISARMED_FIRST,
            )
        } catch (e: IllegalArgumentException) {
            return null // an escape the format cannot hold, or a kind there is none of
        }
    }

    private fun writeDurably(file: File, write: (OutputStream) -> Unit) {
        FileOutputStream(file).use { out ->
            val buffered = out.buffered()
            write(buffered)
            buffered.flush()
            out.fd.sync()
        }
    }

    private companion object {
        /**
         * What the record of an entry says of the version of the app that made it. Without this
         * line it is of the first one, which made no seal. 2 has a seal, and is of a version
         * that deleted the backup first when it removed an entry.
         */
        const val FORMAT = 3

        /** The first format of a version that removes an entry the way [discard] does: a backup that is not there was lost. */
        const val FORMAT_DISARMED_FIRST = 3
        const val MAX_QUARANTINED = 20

        /**
         * Everything an entry may consist of, besides its backup, in the order it is removed. The
         * disarmed backup goes after all of these: for as long as anything else is there, it says
         * that the entry was on its way out.
         */
        val PARTS = listOf("new", "seal", "done", "held", "meta")
        const val KEY_FORMAT = "format"
        const val KEY_TARGET = "target"
        const val KEY_NAME = "name"
        const val KEY_KIND = "kind"
        const val KEY_DATA_SIZE = "data.size"
        const val KEY_DATA_DIGEST = "data.sha256"
        const val KEY_RESULT_SIZE = "result.size"
        const val KEY_RESULT_DIGEST = "result.sha256"
        const val KEY_IDENTITY_LENGTH = "identity.length"
        const val KEY_IDENTITY_LIMIT = "identity.limit"
        const val KEY_IDENTITY_RANGES = "identity.ranges"
        const val KEY_IDENTITY_SAMPLE = "identity.sha256"
    }
}
