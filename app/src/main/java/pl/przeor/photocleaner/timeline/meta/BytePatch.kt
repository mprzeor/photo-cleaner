package pl.przeor.photocleaner.timeline.meta

import java.io.IOException
import java.nio.ByteBuffer

/** Thrown when a file no longer holds what a write left in it, so that write cannot be undone safely. */
class FileChangedException : IOException("The file was changed after the date was written")

/** Thrown when the copy of the original that an undo would put back is no longer what was put away. */
class DamagedUndoException : IOException("The copy of the original kept for the undo is damaged, so the file was left as it is")

/**
 * Carries an in-place write out: [patches] go into the file, then `verify` reads the result back
 * and throws when it is not what was asked for.
 */
fun interface PatchApplier {
    fun run(target: RandomAccessTarget, patches: List<BytePatch>, verify: () -> Unit)

    companion object {
        /**
         * Writes without a record on disk, taking back what it wrote when the write fails. For a
         * private copy, which is thrown away then anyway. A document of the user's is written
         * through a [PatchJournal], which also covers the app being killed half-way.
         */
        val Direct = PatchApplier { target, patches, verify ->
            try {
                BytePatch.write(target, patches)
                verify()
            } catch (e: Exception) {
                try {
                    BytePatch.takeBack(target, patches)
                } catch (again: Exception) {
                    e.addSuppressed(again)
                }
                throw e
            }
        }
    }
}

/**
 * A range of a file that a write changed: what was there before ([old]) and what the write put
 * there ([new]). Enough to take an in-place write back exactly.
 */
class BytePatch(val offset: Long, val old: ByteArray, val new: ByteArray) {
    init {
        require(old.size == new.size) { "A patch keeps the length of what it replaces" }
    }

    /** The patch that takes this one back. */
    fun inverse(): BytePatch = BytePatch(offset, new, old)

    /** True when the write leaves this range exactly as it was. */
    val changesNothing: Boolean get() = old.contentEquals(new)

    /** What a set of patches has left in a file. */
    enum class State {
        /** Every range holds its old bytes. */
        NOT_WRITTEN,
        /** Every range holds its new bytes. */
        WRITTEN,
        /** Each byte is the old or the new one, but not all are the same: the write was cut short. */
        PARTLY_WRITTEN,
        /** Some range holds something else: the file was changed by someone else. */
        CHANGED,
    }

    companion object {
        /**
         * Puts the old bytes back. Nothing is written unless every range still holds exactly what the
         * write left there ([FileChangedException] otherwise), so a file that was edited in the
         * meantime is never patched with stale data. The undo is a write like any other and goes
         * through [apply], so that one cut short is settled too.
         *
         * A file whose ranges all hold the old bytes is already as the undo would leave it, and
         * that is the undo done, not a file that was changed. An undo leaves it so when it wrote
         * its last byte and was stopped before that could be read back: the journal finds such a
         * write complete and lets it stand ([PatchJournal.finish]), and the undo, asked for
         * again, has nothing left to put back.
         *
         * The ranges tell only that the fields the write changed are as it left them. A field it
         * found right already is in none of them, and neither is anything else that makes the
         * file the one that was written to. [stillAsLeft] is asked about that, once the ranges
         * are found to hold what the write left and before anything is written; it throws to
         * refuse. It is not asked about a file in which the undo is already done.
         */
        fun revert(
            target: RandomAccessTarget,
            patches: List<BytePatch>,
            apply: PatchApplier = PatchApplier.Direct,
            stillAsLeft: () -> Unit = {},
        ) {
            // A range the write left as it was has nothing to put back and says nothing about the
            // file: it reads "not written" and "written" alike.
            val changed = patches.filterNot { it.changesNothing }
            when (stateOf(target, changed)) {
                State.WRITTEN -> stillAsLeft()
                State.NOT_WRITTEN -> return
                State.PARTLY_WRITTEN, State.CHANGED -> throw FileChangedException()
            }
            apply.run(target, changed.map { it.inverse() }) {
                if (stateOf(target, changed) != State.NOT_WRITTEN) throw IOException("The file content differs after undoing")
            }
        }

        /** Writes the new bytes of [patches] and flushes them to storage. */
        fun write(target: RandomAccessTarget, patches: List<BytePatch>) {
            for (patch in patches) target.writeFully(patch.offset, ByteBuffer.wrap(patch.new))
            target.flush()
        }

        /**
         * Puts the old bytes back after a write of [patches] that may have stopped anywhere, even
         * inside a range. Throws [FileChangedException] and writes nothing when a range holds bytes
         * that are neither old nor new: the offsets no longer mean what they did.
         */
        fun takeBack(target: RandomAccessTarget, patches: List<BytePatch>) {
            if (stateOf(target, patches) == State.CHANGED) throw FileChangedException()
            for (patch in patches) target.writeFully(patch.offset, ByteBuffer.wrap(patch.old))
            target.flush()
            if (stateOf(target, patches) != State.NOT_WRITTEN) throw IOException("The file content differs after putting it back")
        }

        /** What a write of [patches] has left in [target]; [State.NOT_WRITTEN] when a patch changes nothing. */
        fun stateOf(target: RandomAccessTarget, patches: List<BytePatch>): State {
            var allOld = true
            var allNew = true
            for (patch in patches) {
                val now = current(target, patch)
                if (now.size != patch.old.size) return State.CHANGED
                for (i in now.indices) {
                    val isOld = now[i] == patch.old[i]
                    val isNew = now[i] == patch.new[i]
                    if (!isOld && !isNew) return State.CHANGED
                    if (!isOld) allOld = false
                    if (!isNew) allNew = false
                }
            }
            return when {
                allOld -> State.NOT_WRITTEN
                allNew -> State.WRITTEN
                else -> State.PARTLY_WRITTEN
            }
        }

        private fun current(target: RandomAccessTarget, patch: BytePatch): ByteArray =
            if (patch.offset + patch.new.size > target.size()) ByteArray(0) else Mp4Atoms.readBytes(target, patch.offset, patch.new.size)
    }
}
