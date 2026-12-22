package pl.przeor.photocleaner.geo.safety

import pl.przeor.photocleaner.di.ContentSample
import pl.przeor.photocleaner.di.DocumentKey
import pl.przeor.photocleaner.geo.meta.FilePatch
import pl.przeor.photocleaner.geo.meta.Mp4Atoms
import pl.przeor.photocleaner.geo.meta.RandomAccessTarget
import pl.przeor.photocleaner.geo.meta.contentEquals
import pl.przeor.photocleaner.geo.meta.copyTo
import pl.przeor.photocleaner.geo.meta.isMixOf
import pl.przeor.photocleaner.geo.meta.replaceWith
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.min

/**
 * Thrown when a file is no longer the one a write was made to: it holds neither what the write
 * found, nor what it left, nor anything on the way from one to the other. Another file was put in
 * its place, and the safety copy must not be put back over that.
 */
class FileReplacedException(name: String) : IOException("$name is no longer the file the position was written to")

/**
 * Thrown when a write can never be undone any more, for a reason other than the file having been
 * changed ([FileChangedException]): what would take it back is gone, or was used up some other
 * way. Offering the undo again would be offering something that cannot work.
 */
class UndoLostException(message: String) : IOException(message)

/**
 * False when an undo that failed with [failure] can never go through any more, so that offering
 * it again would be offering something that cannot work: the file was changed since
 * ([FileChangedException]), what takes the write back is gone or was used up
 * ([UndoLostException]), or the copy of the original is damaged ([DamagedBackupException]) –
 * which is found before anything is written, and no later attempt finds it whole again. Any
 * other failure – the storage is out, the file cannot be opened right now – may have passed by
 * the next attempt.
 */
fun undoStillPossibleAfter(failure: Throwable): Boolean =
    failure !is FileChangedException && failure !is UndoLostException && failure !is DamagedBackupException

/**
 * Writes to a file in a way that can always be taken back. Before the file is touched, everything
 * needed to restore it is saved in a [BackupStore]; after the write the file is read back and
 * compared with what was meant to be written. When the write or the check fails the original is
 * restored at once. When even that fails – or the process dies halfway – the backup stays armed in
 * the store and [restore] finishes the job later.
 *
 * A restore that comes later checks two things before it writes: that the safety copy is still
 * what was put away (see [BackupStore.condition]), and that the file is still the one the write
 * was made to. A photo is held against the two whole files the store has of it, the original and
 * the rewritten one. Of a video the store has only the ranges that change, so a sample of the
 * rest of it is kept as well ([BackupStore.Identity]): two videos can have the same bytes where
 * a header is patched, and not in everything else.
 *
 * When either check fails, the file is left alone and the write is given up – but nothing that
 * could still put the file right is thrown away. [setAside] is asked to keep the whole files of
 * a photo somewhere the user can reach: the copy of the original and, when that is damaged or
 * gone, the rewritten photo, which may then be the only whole one – or, damaged itself, hold
 * what neither the copy nor the half-written file has. It returns the new location, or null
 * when it could not, and the entry then stays in the store for a later attempt. What is kept of
 * a video is of use to nobody without the video, and is put in quarantine in the store
 * ([BackupStore.quarantine]). And where one of the two things kept is damaged and the other is
 * enough to make the file whole – the original, or what was being written – that is done instead.
 * Not so when the copy of the original is missing from an entry of an earlier version of the
 * app: that is also what such a version left when it was closed while removing the entry of a
 * write that had been undone ([BackupStore.Entry.lossIsCertain]). To complete that write in a
 * video, or to set the rewritten photo aside where the gallery shows it, would bring back a
 * position the user took out. Such an entry goes into quarantine, whichever of the two it is of.
 *
 * A file that cannot be opened is as a rule only out of reach – its card is out, its provider
 * offline – and the copy waits for it. Only when [isGone] says that the file was deleted is the
 * write given up as well: there is nothing left to put back. The copy of a photo is then set
 * aside like that of one that was replaced, since it may be the only whole one there is; what
 * is kept of a video is ranges of a file that is no more, and is dropped.
 */
class SafeWriter(
    private val store: BackupStore,
    private val setAside: (name: String, copy: File) -> File? = { _, _ -> null },
    private val isGone: (uri: String) -> Boolean = { false },
) {

    /**
     * A verified write: [entry] holds what takes it back, [left] recognises the file as the write
     * left it. [left] lives in memory only; so does the offer to undo.
     */
    class Done internal constructor(val entry: BackupStore.Entry, val left: Fingerprint)

    /**
     * Replaces the whole content of [target]. [produce] gets a copy of the original and returns the
     * file with the new content, which is deleted afterwards. Returns what [undo] needs.
     */
    fun replace(target: RandomAccessTarget, uri: String, name: String, produce: (original: File) -> File): Done {
        val entry = store.open(uri, name, BackupStore.Kind.WHOLE_FILE)
        val replacement = try {
            val produced = produce(store.stage(entry) { target.copyTo(it) })
            try {
                // Kept beside the copy of the original: a file that holds neither, nor a part of each, is another file.
                store.stageResult(entry) { out -> produced.inputStream().use { it.copyTo(out) } }
            } finally {
                produced.delete()
            }
        } catch (e: Throwable) {
            store.discard(entry)
            throw e
        }
        val left = guarded(target, entry, identity = null, unchanged = { target.contentEquals(entry.data) }) {
            target.replaceWith(replacement)
            if (!target.contentEquals(replacement)) throw IOException("The file does not read back the way it was written")
            Fingerprint.ofWhole(target)
        }
        return Done(entry, left)
    }

    /**
     * Changes parts of [target]. [plan] describes the change without making it; [verify] may check
     * the result further and throws when it is not right. Returns what [undo] needs.
     */
    fun patch(
        target: RandomAccessTarget,
        uri: String,
        name: String,
        plan: (RandomAccessTarget) -> FilePatch,
        verify: (RandomAccessTarget) -> Unit = {},
    ): Done {
        val entry = store.open(uri, name, BackupStore.Kind.PATCH)
        val (patch, identity) = try {
            val planned = plan(target)
            val inverse = planned.inverse(target)
            store.stage(entry) { inverse.writeTo(it) }
            store.stageResult(entry) { planned.writeTo(it) }
            planned to identityOf(target, planned, inverse)
        } catch (e: Throwable) {
            store.discard(entry)
            throw e
        }
        val left = guarded(target, entry, identity) {
            patch.applyTo(target)
            if (!patch.isAppliedTo(target)) throw IOException("The file does not read back the way it was written")
            verify(target)
            Fingerprint.ofPatched(target, patch)
        }
        return Done(entry, left)
    }

    /**
     * Takes the write [done] back: [target] becomes, byte for byte, what it was before. Nothing is
     * touched and [FileChangedException] is thrown when [target] no longer holds what that write
     * left in it – the old bytes would overwrite whatever was done to the file since.
     */
    fun undo(target: RandomAccessTarget, done: Done) {
        val entry = done.entry
        if (!done.left.matches(target)) throw FileChangedException(entry.name)
        // Before the entry is made to count as unfinished: the file holds a write that went through,
        // and a copy that turns out to be damaged must not get it taken for one that did not.
        store.verify(entry)
        // A video is recognised later by a sample of what the write left alone. That may have
        // changed since, and may stay: the undo puts back only what the write changed. So the
        // sample is taken again, from the file the undo starts on – the one the check above
        // found to hold what the write left.
        val identity = if (entry.kind == BackupStore.Kind.PATCH) identityOf(target, readPatch(entry.result), readPatch(entry.data)) else null
        // From here on the entry counts as an unfinished write: if the restore is cut short, the next start completes it.
        store.reopen(entry, identity)
        try {
            restore(target, entry)
        } catch (e: Exception) {
            throw IOException(
                "${e.message ?: e.javaClass.simpleName}. The app keeps the copy of the original and restores it the next time it starts.",
                e,
            )
        }
        store.discard(entry)
    }

    /** What became of an undo that was cut short, once the unfinished writes of its file were settled. */
    enum class UndoOutcome {
        /** The file was put back as it was before the write: the undo is done. */
        UNDONE,

        /** The copy of the original is damaged, so the write was completed instead: the position stays in the file. */
        COMPLETED,

        /** The file was replaced by another one or deleted, or nothing kept for it is whole: the write was given up, the file left alone. */
        GIVEN_UP,
    }

    /**
     * What became of the undo of [done], when one was begun, cut short, and then finished by
     * whatever settled the unfinished writes of that file: an undo that fails half-way leaves
     * its entry counting as an unfinished write. Null when nothing of the kind happened.
     *
     * The answer is kept for this write, for as long as the app runs, by whichever writer did
     * the settling – this one, or the one the Timeline part asks before a write of its own. It
     * cannot be read off the file afterwards: the entry is gone by then, and a file that no
     * longer holds what the write left looks the same whether it was put back or changed.
     */
    fun undoOutcome(done: Done): UndoOutcome? = outcomes[keyOf(done.entry)]

    /**
     * Asked before an undo of [done] is tried, and again after the unfinished writes of its file
     * were settled. True when an earlier undo that was cut short has been finished since, so
     * that there is nothing left to do – [undo] itself would now refuse a file that "was changed
     * since". False when the undo is still to be done. Throws [UndoLostException] when it never
     * can be: the write was completed or given up instead, or what takes it back is gone.
     */
    fun undoFinished(done: Done): Boolean {
        val name = done.entry.name
        return when (undoOutcome(done)) {
            UndoOutcome.UNDONE -> true
            UndoOutcome.COMPLETED ->
                throw UndoLostException("The copy of the original of $name is damaged, so the position could not be taken out again and stays in the file")
            UndoOutcome.GIVEN_UP ->
                throw UndoLostException(
                    "The undo of $name was cut short and could not be finished: the file was replaced with another one or deleted since, or the safety copy is damaged. Check the file",
                )
            null -> {
                if (!done.entry.isArmed) throw UndoLostException("The safety copy of $name is gone, so there is nothing to undo")
                false
            }
        }
    }

    private fun keep(entry: BackupStore.Entry, outcome: UndoOutcome) {
        outcomes[keyOf(entry)] = outcome
    }

    private fun keep(entry: BackupStore.Entry, outcome: Settled): Settled {
        keep(entry, if (outcome == Settled.PUT_BACK) UndoOutcome.UNDONE else UndoOutcome.COMPLETED)
        return outcome
    }

    /**
     * True when a write to the document [uri] was left unfinished: not verified, and not taken
     * back either. Throws when that cannot be told right now – see [unfinished].
     */
    fun hasUnfinished(uri: String): Boolean = unfinished(uri).isNotEmpty()

    /**
     * Settles the writes to [target], the open document [uri], that were left unfinished: puts it
     * back as it was before them or, where the copy of the original is damaged and what was
     * being written is not, completes them. Called before anything else is written to that
     * document: until then it may be half-written, and the next start would restore the copy over
     * whatever is written now.
     * Throws when the document cannot be settled just now; the copies stay for the next attempt.
     * Throws as well when a write has to be given up – the document has been replaced by another
     * file, or the copy is damaged: the message says so and where the copy is, and the next
     * attempt finds nothing in the way.
     */
    fun finishUnfinished(target: RandomAccessTarget, uri: String) {
        // The latest write first: each copy holds the file as its own write found it.
        for (entry in unfinished(uri).asReversed()) {
            try {
                keep(entry, settle(target, entry))
            } catch (e: Exception) {
                val givenUp = if (e is FileReplacedException || e is DamagedBackupException) giveUp(entry) else null
                if (givenUp != null && givenUp.over) {
                    keep(entry, UndoOutcome.GIVEN_UP)
                    throw IOException(
                        (if (e is FileReplacedException) {
                            "An earlier write of a position to this file was never finished, and the file has been replaced with another one since."
                        } else {
                            "An earlier write of a position to this file was never finished, and the safety copy is damaged, so the file could not be put back."
                        }) + givenUp.note + " Nothing was written this time; check the file and try again",
                        e,
                    )
                }
                throw IOException(
                    "An earlier write of a position to this file is still unfinished (${e.message ?: e.javaClass.simpleName}), " +
                        "so nothing new was written to it" + givenUp?.let { "." + it.note }.orEmpty(),
                    e,
                )
            }
            // While its copy is there the entry is an unfinished write, and the next start would settle it over what is written now.
            if (!store.discard(entry)) {
                throw IOException("An earlier write of a position to this file was settled, but its safety copy cannot be removed, so nothing new was written to it")
            }
        }
    }

    /** What became of one unfinished write at the start of the app. */
    class Restored(
        val name: String,
        val outcome: Outcome,
        /** Why the file could not be put back, for [Outcome.FAILED]. */
        val failure: Exception? = null,
        /** Where the copy of the original was set aside, when the write was given up and there was a whole file to keep. */
        val kept: File? = null,
        /** Where the rewritten file was set aside – whole, or what is left of it: only when the copy of the original is damaged or gone. */
        val rewritten: File? = null,
        /**
         * What became of the things kept for a write that was given up, as a sentence for the
         * user; empty otherwise. Also there for [Outcome.FAILED] when they were set aside and
         * the write is unfinished all the same, because its entry would not go: where they are
         * is worth knowing whatever comes of the next attempt.
         */
        val note: String = "",
    ) {
        enum class Outcome {
            /** The file is back as it was before the write. */
            PUT_BACK,
            /** It could not be put back yet; the copy stays for the next start. */
            FAILED,
            /** The file has been replaced with another one; it was left alone and the write given up. */
            REPLACED,
            /** The safety copy is damaged; the file was left as the write left it and the write given up. */
            DAMAGED,
            /** The copy of the original is damaged, what was being written is not: the write was completed. */
            COMPLETED,
            /** The file has been deleted; the write was given up and, of a photo, the copy of the original set aside. */
            GONE,
        }
    }

    /**
     * Settles every write that was left unfinished; [open] gives read/write access to a document.
     * Of several writes to one document the latest goes first, and when it cannot be settled
     * the earlier ones wait: each copy holds the file as its own write found it, so restoring an
     * earlier one first would be undone by the later one the next time. A write whose record
     * cannot be read right now may be to any document, so every earlier write waits for it too.
     * A write to a file that was deleted since is given up (see [isGone]); one to a file that
     * merely cannot be opened waits for the next start.
     * Nothing is done, and nothing returned, while the store cannot be looked through at all.
     */
    fun restoreUnfinished(open: (uri: String) -> RandomAccessTarget): List<Restored> {
        val pending = try {
            store.pending()
        } catch (e: IOException) {
            return emptyList() // [hasUnfinished] refuses every write until it can
        }
        val unread = pending.unread.maxOrNull()
        val waiting = HashSet<String>()
        val results = ArrayList<Restored>()
        for (entry in pending.entries.asReversed()) {
            val document = DocumentKey.of(entry.target)
            if (document in waiting) continue
            if (unread != null && entry.id < unread) {
                waiting += document
                results += Restored(entry.name, Restored.Outcome.FAILED, failure = IOException("the record of a later unfinished write cannot be read right now"))
                continue
            }
            results += try {
                val settled = keep(entry, open(entry.target).use { settle(it, entry) })
                // While its copy is there this entry is settled again at the next start. An earlier
                // write to the same file has to wait for that: put back now, it would be undone then.
                if (!store.discard(entry)) waiting += document
                Restored(entry.name, if (settled == Settled.PUT_BACK) Restored.Outcome.PUT_BACK else Restored.Outcome.COMPLETED)
            } catch (e: Exception) {
                val unusable = e is FileReplacedException || e is DamagedBackupException
                // Asked only now that the file would not open, or could not be settled: where it
                // is merely out of reach today, the copy has to be there when it is back.
                val gone = !unusable && gone(entry.target)
                val givenUp = when {
                    unusable -> giveUp(entry)
                    gone -> letGo(entry)
                    else -> null
                }
                if (givenUp != null && givenUp.over) {
                    keep(entry, UndoOutcome.GIVEN_UP)
                    Restored(
                        entry.name,
                        when {
                            gone -> Restored.Outcome.GONE
                            e is FileReplacedException -> Restored.Outcome.REPLACED
                            else -> Restored.Outcome.DAMAGED
                        },
                        kept = givenUp.kept,
                        rewritten = givenUp.rewritten,
                        note = givenUp.note,
                    )
                } else {
                    waiting += document
                    Restored(
                        entry.name,
                        Restored.Outcome.FAILED,
                        failure = e,
                        kept = givenUp?.kept,
                        rewritten = givenUp?.rewritten,
                        note = givenUp?.note.orEmpty(),
                    )
                }
            }
        }
        return results
    }

    /** What became of the things kept for a write that was given up. */
    private class GivenUp(
        /** Where the copy of the original went; null for a video, of which there is no whole file to keep. */
        val kept: File?,
        /** False when that copy is damaged. */
        val whole: Boolean,
        /** Where the rewritten file went, when the copy of the original is not whole: this one may be, or may hold what that copy lacks. */
        val rewritten: File?,
        /** True when nothing was kept at all: what there was could be of no use to anybody any more. */
        val dropped: Boolean = false,
        /** True when the copy of the original of a photo is no longer there at all. */
        val lost: Boolean = false,
        /** False when the rewritten file is damaged as well, and must not be taken for the photo the write was to leave. */
        val rewrittenWhole: Boolean = true,
        /**
         * False when the entry could neither be removed nor be put in quarantine. It is then an
         * unfinished write still, for the next attempt to give up again, and everything that
         * waits for it goes on waiting.
         */
        val over: Boolean = true,
    ) {
        val note: String
            get() = when {
                dropped -> ""
                lost -> " The copy of the original is gone."
                kept == null -> " What the app had saved of the file is kept in its own storage."
                whole -> " The copy of the original was kept as ${kept.path}."
                else -> " What is left of the copy of the original was kept as ${kept.path}."
            } + rewritten?.let {
                if (rewrittenWhole) " The file as the write was to leave it was kept as ${it.path}."
                else " What is left of the file as the write was to leave it was kept as ${it.path}."
            }.orEmpty()
    }

    /**
     * Gives the write of [entry] up without touching its file, and without throwing away what
     * could still put that file right. Of a photo the copy of the original goes where the user
     * can reach it and, when that copy is damaged or gone, so does the rewritten photo: either
     * may be all there is of a file that was cut short. A rewritten photo that is damaged itself
     * goes there too, and is called what is left of one: it may still hold what the half-written
     * file does not. What is kept of a video stays in the store, out of the way – and so does
     * a rewritten photo that may hold a position the user took out again (see
     * [BackupStore.Entry.lossIsCertain]). Returns null, and the entry stays an unfinished write,
     * when that could not be done.
     *
     * An entry that was given up and cannot be removed goes into quarantine as well: left as it
     * is it would still be an unfinished write, given up anew – with another copy set aside – at
     * every start and before every write, and nothing could be written to its file any more. When
     * that fails too the write is not over ([GivenUp.over]).
     */
    private fun giveUp(entry: BackupStore.Entry): GivenUp? {
        if (entry.kind == BackupStore.Kind.PATCH) return outOfTheWay(entry)
        val condition = runCatching { store.condition(entry) }.getOrNull() ?: return null
        // A copy that is not there cannot be kept anywhere, and never will be: that must not hold up the rest.
        val lost = !condition.data && !entry.data.exists()
        if (lost && !entry.lossIsCertain) return outOfTheWay(entry)
        val kept = if (lost) null else runCatching { setAside(entry.name, entry.data) }.getOrNull() ?: return null
        val rewritten = if (!condition.data && entry.result.exists()) {
            runCatching { setAside(REWRITTEN + entry.name, entry.result) }.getOrNull() ?: return null
        } else {
            null
        }
        val over = store.discard(entry) || store.quarantine(entry)
        return GivenUp(kept, condition.data, rewritten, lost = lost, rewrittenWhole = condition.result, over = over)
    }

    /** Gives the write of [entry] up with everything that is kept of it left in the store; null when that could not be put down. */
    private fun outOfTheWay(entry: BackupStore.Entry): GivenUp? =
        if (store.quarantine(entry)) GivenUp(null, whole = false, rewritten = null) else null

    /**
     * Gives up the write of [entry] to a file that was deleted. Of a photo the copies go where
     * the user can reach them, as in [giveUp]. What is kept of a video is the ranges the write
     * changed, which put nothing right without the video, so it is dropped. Returns null, and
     * the entry stays an unfinished write, when that could not be done.
     */
    private fun letGo(entry: BackupStore.Entry): GivenUp? = when (entry.kind) {
        BackupStore.Kind.WHOLE_FILE -> giveUp(entry)
        BackupStore.Kind.PATCH -> if (store.discard(entry)) GivenUp(null, whole = false, rewritten = null, dropped = true) else null
    }

    /** True only when [isGone] says so: one that cannot tell right now has not said that the file is gone. */
    private fun gone(uri: String): Boolean = runCatching { isGone(uri) }.getOrDefault(false)

    /**
     * The unfinished writes to the document [uri], oldest first, whichever picked folder they went
     * through. Throws when the store, or the record of an unfinished write in it, cannot be read
     * right now: that write may be to this very document, and nobody can tell.
     */
    private fun unfinished(uri: String): List<BackupStore.Entry> {
        val interrupted = try {
            store.interrupted()
        } catch (e: IOException) {
            throw IOException("The unfinished writes cannot be looked up right now (${e.message}), so nothing was written to this file", e)
        }
        return interrupted.filter { DocumentKey.same(it.target, uri) }
    }

    /**
     * Puts [target] back as it was before the write [entry] belongs to and checks that it is.
     * Writes nothing and throws [DamagedBackupException] when what the store keeps is no longer
     * what was put away, and [FileReplacedException] when [target] is no longer the file that
     * write was made to.
     */
    fun restore(target: RandomAccessTarget, entry: BackupStore.Entry) {
        store.verify(entry)
        when (entry.kind) {
            BackupStore.Kind.WHOLE_FILE -> putBackWhole(target, entry)
            BackupStore.Kind.PATCH -> {
                val identity = identityOf(entry)
                if (identity != null && !identity.holdsFor(target)) throw FileReplacedException(entry.name)
                putBackPatched(target, entry, checkRanges = true)
            }
        }
    }

    private enum class Settled { PUT_BACK, COMPLETED }

    /**
     * What [restore] does, for a write found unfinished later, when more can have happened to
     * what the store keeps. As long as both things kept are what was put away this is [restore].
     * When one of them is damaged the other is used as far as it can be on its own: the copy of
     * the original to put the file back, what was being written to complete the write. Throws
     * like [restore] when neither can be done.
     */
    private fun settle(target: RandomAccessTarget, entry: BackupStore.Entry): Settled {
        val condition = store.condition(entry)
        if (condition.data && condition.result) {
            restore(target, entry)
            return Settled.PUT_BACK
        }
        when (entry.kind) {
            // Without the other whole file there is nothing to tell a half-written photo from
            // another one by. Only a file that is one of the two already needs nothing done.
            BackupStore.Kind.WHOLE_FILE -> return when {
                condition.data && target.contentEquals(entry.data) -> Settled.PUT_BACK
                condition.result && target.contentEquals(entry.result) -> Settled.COMPLETED
                else -> throw DamagedBackupException(entry.name)
            }
            // The sample says that this is the video; either patch then makes it whole from
            // wherever the write stopped.
            BackupStore.Kind.PATCH -> {
                val identity = identityOf(entry) ?: throw DamagedBackupException(entry.name)
                if (!condition.data && !condition.result) throw DamagedBackupException(entry.name)
                if (!identity.holdsFor(target)) throw FileReplacedException(entry.name)
                if (condition.data) {
                    putBackPatched(target, entry, checkRanges = false)
                    return Settled.PUT_BACK
                }
                // The write may have been undone, and this be what an earlier version of the app
                // had not removed yet: to complete it would put the position back into the video.
                if (!entry.data.exists() && !entry.lossIsCertain) throw DamagedBackupException(entry.name)
                val written = readPatch(entry.result)
                written.applyTo(target)
                if (!written.isAppliedTo(target)) throw IOException("The file does not read back the way it was to be written")
                return Settled.COMPLETED
            }
        }
    }

    private fun putBackWhole(target: RandomAccessTarget, entry: BackupStore.Entry) {
        // An entry of an earlier version of the app has nothing to hold the file against.
        if (entry.result.isFile && !target.isMixOf(entry.data, entry.result)) throw FileReplacedException(entry.name)
        target.replaceWith(entry.data)
        if (!target.contentEquals(entry.data)) throw IOException("The restored file differs from the safety copy")
    }

    /** [checkRanges] holds the bytes the write changes against the two patches; possible only while both are what was put away. */
    private fun putBackPatched(target: RandomAccessTarget, entry: BackupStore.Entry, checkRanges: Boolean) {
        val original = readPatch(entry.data)
        if (checkRanges && entry.result.isFile && !readPatch(entry.result).isUnderWay(target, original)) throw FileReplacedException(entry.name)
        original.applyTo(target)
        if (!original.isAppliedTo(target)) throw IOException("The restored file differs from the safety copy")
    }

    /**
     * The identity put down for [entry]; null in an entry of an earlier version of the app, which
     * is then recognised by the ranges of its patches alone. An entry of this version that has
     * none has lost it.
     */
    private fun identityOf(entry: BackupStore.Entry): BackupStore.Identity? =
        store.identity(entry) ?: if (entry.isLegacy) null else throw DamagedBackupException(entry.name)

    /**
     * What stays as it is in [target] all the way while [forward] is applied to it or taken back
     * with [inverse]: everything that neither writes, up to the smaller of the two sizes. Taken
     * from the file before the write.
     */
    private fun identityOf(target: RandomAccessTarget, forward: FilePatch, inverse: FilePatch): BackupStore.Identity {
        val length = min(forward.size, inverse.size)
        val ranges = (forward.writes + inverse.writes)
            .filter { it.bytes.isNotEmpty() && it.offset < length }
            .map { it.offset until it.offset + it.bytes.size }
        return BackupStore.Identity(length, max(forward.size, inverse.size), ranges, sampleOf(target, length, ranges))
    }

    private fun BackupStore.Identity.holdsFor(target: RandomAccessTarget): Boolean =
        target.size() in length..limit && sampleOf(target, length, ranges).contentEquals(sample)

    private fun sampleOf(target: RandomAccessTarget, length: Long, ranges: List<LongRange>): ByteArray =
        ContentSample.of(length, ranges) { position, size -> Mp4Atoms.readBytes(target, position, size) }

    private fun readPatch(file: File): FilePatch = file.inputStream().buffered().use(FilePatch::readFrom)

    /**
     * Arms [entry], makes sure with [unchanged] that the file is still the one the copy was taken
     * of, runs [write], marks the write as complete and, when any of that fails, restores
     * the original before reporting the failure. Putting the mark down is part of the write: without
     * it the next start would take the write back, so a write that cannot be marked is taken back
     * here, where the caller hears of it.
     */
    private fun <T> guarded(
        target: RandomAccessTarget,
        entry: BackupStore.Entry,
        identity: BackupStore.Identity?,
        unchanged: () -> Boolean = { true },
        write: () -> T,
    ): T {
        store.arm(entry, identity)
        // The copy of the original was taken before the new version was made, and the lock this
        // app writes under does not hold other apps off. Nothing has been written yet, so nothing
        // is put back either: the copy would only undo what the other app did.
        val same = try {
            unchanged()
        } catch (e: Throwable) {
            store.discard(entry)
            throw e
        }
        if (!same) {
            store.discard(entry)
            throw IOException("The file was changed while its new version was being prepared, so nothing was written to it. Try again")
        }
        try {
            val result = write()
            store.commit(entry)
            return result
        } catch (failure: Throwable) {
            val reason = failure.message ?: failure.javaClass.simpleName
            try {
                restore(target, entry)
            } catch (restoreFailure: Throwable) {
                // The entry stays armed, so the restore is tried again before the next write to this file and on the next start.
                throw IOException(
                    "$reason. The file could not be put back as it was yet (${restoreFailure.message ?: restoreFailure.javaClass.simpleName}); " +
                        "The app keeps a copy of the original and restores it the next time it starts.",
                    failure,
                )
            }
            store.discard(entry)
            throw IOException("$reason. The file was put back as it was.", failure)
        }
    }

    private companion object {
        /** Put before the name of a rewritten photo that is set aside beside what is left of its original. */
        const val REWRITTEN = "rewritten_"

        /**
         * What became of the entries that were settled as unfinished writes while the app has been
         * running, by where their copy was kept. Shared by all writers: the one that settles an
         * entry is seldom the one that is asked about it. Nothing here outlives the process, and
         * neither does anything that could ask.
         */
        val outcomes = ConcurrentHashMap<String, UndoOutcome>()

        fun keyOf(entry: BackupStore.Entry): String = entry.data.absolutePath
    }
}
