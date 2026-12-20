package pl.przeor.photocleaner.timeline.meta

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import pl.przeor.photocleaner.timeline.meta.Mp4Samples.ByteArrayTarget

class BytePatchTest {
    private fun bytes(size: Int) = ByteArray(size) { (it * 7 + 3).toByte() }

    private fun changed(source: ByteArray, vararg positions: Int): ByteArray =
        source.copyOf().also { copy -> positions.forEach { copy[it] = (copy[it] + 1).toByte() } }

    /** One patch for every run of bytes in which [after] differs from [before], positioned at [baseOffset]. */
    private fun patchesBetween(before: ByteArray, after: ByteArray, baseOffset: Long): List<BytePatch> {
        val result = ArrayList<BytePatch>()
        var i = 0
        while (i < before.size) {
            if (before[i] == after[i]) {
                i++
                continue
            }
            var end = i
            while (end < before.size && before[end] != after[end]) end++
            result += BytePatch(baseOffset + i, before.copyOfRange(i, end), after.copyOfRange(i, end))
            i = end
        }
        return result
    }

    @Test
    fun applyingThePatchesBackwardsGivesTheOriginal() {
        val before = bytes(300)
        val after = changed(before, 0, 5, 40, 41, 42, 120, 128, 299)
        val target = ByteArrayTarget(ByteArray(50) + after + ByteArray(20))
        val untouchedAround = target.data.copyOf()

        BytePatch.revert(target, patchesBetween(before, after, 50))

        assertArrayEquals(before, target.data.copyOfRange(50, 350))
        assertArrayEquals(untouchedAround.copyOfRange(0, 50), target.data.copyOfRange(0, 50))
        assertArrayEquals(untouchedAround.copyOfRange(350, 370), target.data.copyOfRange(350, 370))
    }

    @Test
    fun aFileThatChangedSinceTheWriteIsLeftCompletelyAlone() {
        val before = bytes(120)
        val after = changed(before, 3, 60, 110)
        val patches = patchesBetween(before, after, 0)

        // The last patched range was edited by someone else: not even the first two may be reverted.
        val edited = ByteArrayTarget(changed(after, 110))
        val snapshot = edited.data.copyOf()
        try {
            BytePatch.revert(edited, patches)
            fail("A changed file must not be patched")
        } catch (expected: FileChangedException) {
            assertArrayEquals(snapshot, edited.data)
        }

        // A file that became shorter than a patched range is refused the same way.
        val truncated = ByteArrayTarget(after.copyOf(100))
        try {
            BytePatch.revert(truncated, patches)
            fail("A truncated file must not be patched")
        } catch (expected: FileChangedException) {
            assertArrayEquals(after.copyOf(100), truncated.data)
        }
    }

    @Test
    fun changesOutsideThePatchedRangesDoNotBlockTheUndo() {
        val before = bytes(120)
        val after = changed(before, 3, 60)
        val target = ByteArrayTarget(changed(after, 100)) // e.g. another tool touched an unrelated field
        BytePatch.revert(target, patchesBetween(before, after, 0))
        assertArrayEquals(changed(before, 100), target.data)
    }

    @Test
    fun aRangeTheWriteLeftAsItWasDoesNotStopTheUndo() {
        val before = bytes(64)
        val after = changed(before, 5)
        val same = BytePatch(40, before.copyOfRange(40, 48), before.copyOfRange(40, 48))
        assertTrue(same.changesNothing)
        val patches = patchesBetween(before, after, 0) + same

        val target = ByteArrayTarget(after.copyOf())
        BytePatch.revert(target, patches)
        assertArrayEquals(before, target.data)

        // Nothing but such ranges: there is nothing to undo and nothing to refuse.
        val untouched = ByteArrayTarget(before.copyOf())
        BytePatch.revert(untouched, listOf(same))
        assertArrayEquals(before, untouched.data)

        // What became of such a range since is not the undo's business: it writes nothing there.
        val edited = ByteArrayTarget(changed(after, 41))
        BytePatch.revert(edited, patches)
        assertArrayEquals(changed(before, 41), edited.data)
    }

    @Test
    fun anUndoThatIsAlreadyInTheFileIsDoneAndWritesNothing() {
        val before = bytes(120)
        val after = changed(before, 3, 60, 110)
        val patches = patchesBetween(before, after, 0)
        var runs = 0
        val counting = PatchApplier { file, inverse, verify ->
            runs++
            PatchApplier.Direct.run(file, inverse, verify)
        }

        // Every range holds its old bytes: an earlier undo got as far as its last byte. That is
        // not a file changed by someone else. Bytes elsewhere are nobody's business here.
        val undone = ByteArrayTarget(changed(before, 100))
        BytePatch.revert(undone, patches, counting)
        assertEquals(0, runs)
        assertArrayEquals(changed(before, 100), undone.data)

        // An undo that is only partly in the file is not done: that file is somebody else's now.
        val partly = ByteArrayTarget(changed(before, 60))
        try {
            BytePatch.revert(partly, patches, counting)
            fail("A file that holds part of the write must not be patched")
        } catch (expected: FileChangedException) {
            assertArrayEquals(changed(before, 60), partly.data)
        }
        assertEquals(0, runs)

        // The usual case still goes through the applier, once.
        val written = ByteArrayTarget(after.copyOf())
        BytePatch.revert(written, patches, counting)
        assertEquals(1, runs)
        assertArrayEquals(before, written.data)
    }

    @Test
    fun revertingNothingDoesNothing() {
        val target = ByteArrayTarget(bytes(10))
        BytePatch.revert(target, emptyList())
        assertArrayEquals(bytes(10), target.data)
    }

    @Test(expected = IllegalArgumentException::class)
    fun aPatchKeepsItsLength() {
        BytePatch(0, ByteArray(2), ByteArray(3))
    }
}
