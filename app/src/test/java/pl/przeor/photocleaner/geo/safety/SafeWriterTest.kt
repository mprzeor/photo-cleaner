package pl.przeor.photocleaner.geo.safety

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import pl.przeor.photocleaner.di.ContentSample
import pl.przeor.photocleaner.geo.meta.ChannelTarget
import pl.przeor.photocleaner.geo.meta.FilePatch
import pl.przeor.photocleaner.geo.meta.Mp4GpsWriter
import pl.przeor.photocleaner.geo.meta.Mp4TestSupport.atom
import pl.przeor.photocleaner.geo.meta.Mp4TestSupport.ftyp
import pl.przeor.photocleaner.geo.meta.Mp4TestSupport.mdat
import pl.przeor.photocleaner.geo.meta.Mp4TestSupport.stco
import pl.przeor.photocleaner.geo.meta.Mp4TestSupport.topLevel
import pl.przeor.photocleaner.geo.meta.Mp4TestSupport.trak
import pl.przeor.photocleaner.geo.meta.Mp4TestSupport.withTarget
import pl.przeor.photocleaner.geo.meta.RandomAccessTarget
import pl.przeor.photocleaner.geo.meta.copyTo
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer

class SafeWriterTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val backups: File by lazy { File(temp.root, "backups") }
    private val store by lazy { BackupStore(backups) }
    private val writer by lazy { SafeWriter(store) }

    /** Larger than the copy buffer, so a whole-file write takes several steps and can die between them. */
    private val original = ByteArray(700_000) { (it * 7 % 253).toByte() }
    private val edited = ByteArray(700_123) { (it * 13 % 251).toByte() }

    private fun photo(): File = temp.newFile("IMG_1.jpg").also { it.writeBytes(original) }

    private fun editedCopy(): File = temp.newFile().also { it.writeBytes(edited) }

    /** Storage that fails after [budget] written bytes: once when [heals], otherwise for good. */
    private class Flaky(private val inner: RandomAccessTarget, private var budget: Long, private val heals: Boolean) : RandomAccessTarget by inner {
        override fun writeFully(position: Long, src: ByteBuffer) {
            if (src.remaining() <= budget) {
                if (budget != Long.MAX_VALUE) budget -= src.remaining()
                inner.writeFully(position, src)
                return
            }
            val part = src.duplicate()
            part.limit(part.position() + budget.toInt())
            inner.writeFully(position, part)
            budget = if (heals) Long.MAX_VALUE else 0
            throw IOException("storage failed")
        }
    }

    /** Storage that cannot be read for as long as [blind] says so. */
    private class Blind(private val inner: RandomAccessTarget, private val blind: () -> Boolean) : RandomAccessTarget by inner {
        override fun readFully(position: Long, dst: ByteBuffer) {
            if (blind()) throw IOException("storage cannot be read")
            inner.readFully(position, dst)
        }
    }

    /** Runs [before] ahead of every write: the moment the file is being changed and its copy is armed. */
    private class Watched(private val inner: RandomAccessTarget, private val before: () -> Unit) : RandomAccessTarget by inner {
        override fun writeFully(position: Long, src: ByteBuffer) {
            before()
            inner.writeFully(position, src)
        }
    }

    private fun open(file: File): RandomAccessTarget {
        val raf = RandomAccessFile(file, "rw")
        return ChannelTarget(raf.channel, raf.channel, listOf(raf))
    }

    /** Stands for a storage that will not take the mark of a finished write (it is full, say). */
    private fun blockTheMark() {
        val armed = backups.list()!!.single { it.endsWith(".data") }
        File(backups, armed.removeSuffix(".data") + ".done").mkdir()
    }

    // One photo, addressed through two folders the user picked: DCIM, and DCIM/Camera inside it.
    private val storage = "content://com.android.externalstorage.documents"
    private val throughDcim = "$storage/tree/primary%3ADCIM/document/primary%3ADCIM%2FCamera%2FIMG_1.jpg"
    private val throughCamera = "$storage/tree/primary%3ADCIM%2FCamera/document/primary%3ADCIM%2FCamera%2FIMG_1.jpg"
    private val neighbour = "$storage/tree/primary%3ADCIM/document/primary%3ADCIM%2FCamera%2FIMG_2.jpg"

    /** A write that failed and could not be rolled back: the file is damaged and its copy stays armed. */
    private fun leftUnfinished(file: File, uri: String) {
        failure { withTarget(file) { writer.replace(Flaky(it, budget = 300_000, heals = false), uri, file.name) { editedCopy() } } }
        assertFalse(file.readBytes().contentEquals(original))
    }

    private fun failure(block: () -> Unit): IOException =
        try {
            block()
            throw AssertionError("expected the write to fail")
        } catch (e: IOException) {
            e
        }

    // ---- whole-file writes (photos) -----------------------------------------------------------

    @Test
    fun `replace swaps the content and the entry brings the original back`() {
        val file = photo()

        val entry = withTarget(file) { writer.replace(it, "uri", file.name) { editedCopy() } }.entry

        assertArrayEquals(edited, file.readBytes())
        assertTrue(entry.isCommitted)
        assertTrue(store.interrupted().isEmpty())

        withTarget(file) { writer.restore(it, entry) }
        assertArrayEquals(original, file.readBytes())
    }

    @Test
    fun `the producer gets the untouched original and its file is removed afterwards`() {
        val file = photo()
        var seen: ByteArray? = null
        val produced = editedCopy()

        withTarget(file) {
            writer.replace(it, "uri", file.name) { copy ->
                seen = copy.readBytes()
                produced
            }
        }

        assertArrayEquals(original, seen)
        assertFalse(produced.exists())
    }

    @Test
    fun `a producer that fails leaves the file and the store untouched`() {
        val file = photo()

        val error = failure { withTarget(file) { writer.replace(it, "uri", file.name) { throw IOException("not a picture") } } }

        assertEquals("not a picture", error.message)
        assertArrayEquals(original, file.readBytes())
        assertEquals(emptyList<String>(), backups.list()!!.toList())
    }

    @Test
    fun `a photo that was changed while its new version was being made is left as it is now`() {
        val file = photo()

        val error = failure {
            withTarget(file) {
                writer.replace(it, "uri", file.name) {
                    changeByte(file, 1234) // another app, which the lock of this one does not hold off
                    editedCopy()
                }
            }
        }

        assertTrue(error.message, error.message!!.contains("was changed while its new version was being prepared"))
        // Neither written over nor "put back": the copy holds the file as it was before that change.
        val changed = original.copyOf().also { it[1234] = (it[1234].toInt() xor 0x01).toByte() }
        assertArrayEquals(changed, file.readBytes())
        assertTrue(store.interrupted().isEmpty())
        assertEquals(emptyList<String>(), backups.list()!!.toList())

        // And nothing of it stands in the way of the next write.
        withTarget(file) { writer.replace(it, "uri", file.name) { editedCopy() } }
        assertArrayEquals(edited, file.readBytes())
    }

    @Test
    fun `a photo that cannot be looked at once more before the write is left alone`() {
        val file = photo()
        var blind = false

        val error = failure {
            withTarget(file) {
                writer.replace(Blind(it) { blind }, "uri", file.name) {
                    blind = true
                    editedCopy()
                }
            }
        }

        assertEquals("storage cannot be read", error.message)
        assertArrayEquals(original, file.readBytes())
        assertTrue(store.interrupted().isEmpty())
        assertEquals(emptyList<String>(), backups.list()!!.toList())
    }

    @Test
    fun `a write that fails halfway is rolled back at once`() {
        val file = photo()

        val error = failure {
            withTarget(file) { writer.replace(Flaky(it, budget = 300_000, heals = true), "uri", file.name) { editedCopy() } }
        }

        assertTrue(error.message, error.message!!.contains("storage failed") && error.message!!.contains("was put back as it was"))
        assertArrayEquals(original, file.readBytes())
        assertEquals(emptyList<String>(), backups.list()!!.toList())
    }

    @Test
    fun `when the roll back fails as well the original is restored later from the store`() {
        val file = photo()

        val error = failure {
            withTarget(file) { writer.replace(Flaky(it, budget = 300_000, heals = false), "uri", file.name) { editedCopy() } }
        }

        assertTrue(error.message, error.message!!.contains("keeps a copy of the original"))
        assertFalse("the file is damaged for now", file.readBytes().contentEquals(original))

        // The app starts again: the armed entry is found and the original put back.
        val afterRestart = BackupStore(backups)
        val entry = afterRestart.interrupted().single()
        assertEquals("uri", entry.target)
        withTarget(file) { SafeWriter(afterRestart).restore(it, entry) }

        assertArrayEquals(original, file.readBytes())
    }

    @Test
    fun `a write that cannot be marked as complete is taken back at once`() {
        // Left in the file without its mark, it would be reported as failed now and silently taken back on the next start.
        val file = photo()

        val error = failure {
            withTarget(file) { writer.replace(Watched(it) { blockTheMark() }, "uri", file.name) { editedCopy() } }
        }

        assertTrue(error.message, error.message!!.contains("Cannot record that the write is complete") && error.message!!.contains("was put back as it was"))
        assertArrayEquals(original, file.readBytes())
        assertEquals(emptyList<String>(), backups.list()!!.toList())
    }

    // ---- what a write left unfinished, before the next write to that file ---------------------------

    @Test
    fun `an unfinished write to a file of Documents is found under the other id of that file`() {
        // The storage provider has two: which one an address holds depends on where the folder was picked.
        val file = photo()
        leftUnfinished(file, "$storage/tree/home%3AScans/document/home%3AScans%2FIMG_1.jpg")
        val underTheVolume = "$storage/tree/primary%3ADocuments/document/primary%3ADocuments%2FScans%2FIMG_1.jpg"

        assertTrue("the next write would go over a half-written file", writer.hasUnfinished(underTheVolume))
        withTarget(file) { writer.finishUnfinished(it, underTheVolume) }

        assertArrayEquals(original, file.readBytes())
        assertEquals(emptyList<String>(), backups.list()!!.toList())
    }

    @Test
    fun `an unfinished write is taken back before the next write, through whichever folder that comes`() {
        val file = photo()
        leftUnfinished(file, throughDcim)

        assertTrue(writer.hasUnfinished(throughCamera))
        assertFalse(writer.hasUnfinished(neighbour))
        withTarget(file) { writer.finishUnfinished(it, throughCamera) }

        assertArrayEquals(original, file.readBytes())
        assertFalse(writer.hasUnfinished(throughCamera))
        assertEquals(emptyList<String>(), backups.list()!!.toList())
    }

    @Test
    fun `taking an unfinished write back leaves the copies of other files alone`() {
        val file = photo()
        leftUnfinished(file, throughDcim)
        val damaged = file.readBytes()

        withTarget(file) { writer.finishUnfinished(it, neighbour) }

        assertArrayEquals(damaged, file.readBytes())
        assertTrue(writer.hasUnfinished(throughDcim))
    }

    @Test
    fun `while the file cannot be put back nothing new may be written to it`() {
        val file = photo()
        leftUnfinished(file, throughDcim)

        val error = failure { withTarget(file) { writer.finishUnfinished(Flaky(it, budget = 0, heals = false), throughCamera) } }

        assertTrue(error.message, error.message!!.startsWith("An earlier write of a position to this file is still unfinished"))
        assertTrue(writer.hasUnfinished(throughDcim))
        withTarget(file) { writer.finishUnfinished(it, throughCamera) }
        assertArrayEquals(original, file.readBytes())
    }

    /**
     * Two writes to one file, both left unfinished by the writer itself, with everything it keeps
     * for each: the second found the file as the first left it, and was cut short as well.
     */
    private fun twoUnfinishedWrites(file: File, firstAddress: String = throughDcim, secondAddress: String = throughCamera) {
        leftUnfinished(file, firstAddress)
        val asTheFirstLeftIt = file.readBytes()
        Thread.sleep(3) // the copies are told apart by the time in their names
        failure {
            withTarget(file) { target ->
                writer.replace(Flaky(target, budget = 200_000, heals = false), secondAddress, file.name) { temp.newFile().also { it.writeBytes(another) } }
            }
        }
        val (first, second) = store.interrupted()
        assertTrue(first.id < second.id)
        assertArrayEquals(original, first.data.readBytes())
        assertArrayEquals(edited, first.result.readBytes())
        assertArrayEquals(asTheFirstLeftIt, second.data.readBytes())
        assertArrayEquals(another, second.result.readBytes())
        // The start of the second write, then what the first left, then the original: written over from the start, never cut.
        assertArrayEquals(another.copyOf(200_000) + edited.copyOfRange(200_000, 300_000) + original.copyOfRange(300_000, 700_000), file.readBytes())
    }

    @Test
    fun `of two unfinished writes to one file the later one is taken back first`() {
        val file = photo()
        twoUnfinishedWrites(file)
        // The earlier copy does not know this file: taken first, it would be given up for good.
        assertTrue(failure { withTarget(file) { writer.restore(it, store.interrupted().first()) } } is FileReplacedException)

        val restored = writer.restoreUnfinished { open(file) }

        assertEquals(listOf<Exception?>(null, null), restored.map { it.failure })
        assertArrayEquals("the file is as the first write left it, not as it was", original, file.readBytes())
        assertTrue(store.interrupted().isEmpty())
    }

    @Test
    fun `it waits as well when the two were made under the two ids of a file of Documents`() {
        val file = photo()
        twoUnfinishedWrites(file, "$storage/document/home%3AIMG_1.jpg", "$storage/document/primary%3ADocuments%2FIMG_1.jpg")
        val damaged = file.readBytes()

        var opened = 0
        val today = writer.restoreUnfinished { if (++opened == 1) throw IOException("busy") else open(file) }

        assertEquals(listOf("busy"), today.map { it.failure?.message })
        assertEquals("the earlier one was not left alone", 1, opened)
        assertArrayEquals(damaged, file.readBytes())
        assertEquals(listOf<Exception?>(null, null), writer.restoreUnfinished { open(file) }.map { it.failure })
        assertArrayEquals(original, file.readBytes())
    }

    @Test
    fun `an earlier unfinished write waits while the later one cannot be taken back`() {
        val file = photo()
        twoUnfinishedWrites(file)
        val damaged = file.readBytes()

        // This start the file cannot be opened for the later write. Restoring the earlier copy
        // now would be undone the next time, by the later copy going over it.
        var opened = 0
        val today = writer.restoreUnfinished { if (++opened == 1) throw IOException("busy") else open(file) }

        assertEquals(listOf("busy"), today.map { it.failure?.message })
        assertArrayEquals(damaged, file.readBytes())
        assertEquals(2, store.interrupted().size)

        assertEquals(listOf<Exception?>(null, null), writer.restoreUnfinished { open(file) }.map { it.failure })
        assertArrayEquals(original, file.readBytes())
    }

    @Test
    fun `an earlier unfinished write waits while the copy of the later one will not go away`() {
        // The later write is taken back, and stays an unfinished write all the same: the next
        // start takes it back once more. The earlier one, put back today, would be undone by that.
        val file = photo()
        twoUnfinishedWrites(file)
        val asTheFirstLeftIt = store.interrupted().last().data.readBytes()
        assumeTrue(backups.setWritable(false))
        try {
            val today = writer.restoreUnfinished { open(file) }
            assumeTrue(store.interrupted().size == 2) // not when the tests run as root

            assertEquals(listOf(SafeWriter.Restored.Outcome.PUT_BACK), today.map { it.outcome })
            assertArrayEquals(asTheFirstLeftIt, file.readBytes())
        } finally {
            backups.setWritable(true)
        }

        assertEquals(listOf<Exception?>(null, null), writer.restoreUnfinished { open(file) }.map { it.failure })
        assertArrayEquals(original, file.readBytes())
        assertTrue(store.interrupted().isEmpty())
    }

    @Test
    fun `before the next write both are taken back, the later one first`() {
        val file = photo()
        twoUnfinishedWrites(file)

        withTarget(file) { writer.finishUnfinished(it, throughCamera) }

        assertArrayEquals(original, file.readBytes())
        assertTrue(store.interrupted().isEmpty())
    }

    @Test
    fun `unfinished writes to different files are each taken back`() {
        val photo = photo()
        val other = temp.newFile("IMG_2.jpg").also { it.writeBytes(edited) }
        leftUnfinished(photo, throughDcim)
        failure {
            withTarget(other) { target ->
                writer.replace(Flaky(target, budget = 100_000, heals = false), neighbour, other.name) { temp.newFile().also { it.writeBytes(another) } }
            }
        }

        // The first file opened fails; the other one must not wait for it.
        var opened = 0
        val restored = writer.restoreUnfinished { uri ->
            if (++opened == 1) throw IOException("busy") else open(if (uri == neighbour) other else photo)
        }

        assertEquals(2, restored.size)
        assertEquals(1, restored.count { it.failure == null })
        assertEquals(1, store.interrupted().size)
    }

    // ---- when the store itself cannot be read ------------------------------------------------------

    /** Makes [record] fail to read, as a storage error does, without damaging it; returns what makes it readable again. */
    private fun unreadable(record: File): () -> Unit {
        val bytes = record.readBytes()
        assertTrue(record.delete() && record.mkdir())
        return {
            assertTrue(record.delete())
            record.writeBytes(bytes)
        }
    }

    private fun recordOf(entry: BackupStore.Entry) = File(backups, "${entry.id}.meta")

    @Test
    fun `while the record of an unfinished write cannot be read nothing is written to any file`() {
        val file = photo()
        leftUnfinished(file, throughDcim)
        val halfWritten = file.readBytes()
        val readable = unreadable(recordOf(store.interrupted().single()))

        // It may be about any file: the one asked for, or its neighbour.
        for (uri in listOf(throughCamera, neighbour)) {
            val error = failure { writer.hasUnfinished(uri) }
            assertEquals(
                "The unfinished writes cannot be looked up right now (The record of an unfinished write cannot be read right now), so nothing was written to this file",
                error.message,
            )
            assertTrue(failure { withTarget(file) { writer.finishUnfinished(it, uri) } }.message!!.startsWith("The unfinished writes cannot be looked up"))
        }
        assertEquals(emptyList<SafeWriter.Restored>(), writer.restoreUnfinished { open(file) })
        store.sweep()
        assertArrayEquals(halfWritten, file.readBytes())

        readable()
        assertEquals(SafeWriter.Restored.Outcome.PUT_BACK, writer.restoreUnfinished { open(file) }.single().outcome)
        assertArrayEquals(original, file.readBytes())
    }

    @Test
    fun `an earlier write waits while the record of a later one cannot be read`() {
        // The later one may be a write to the same file, and then it has to be taken back first.
        val earlier = photo()
        leftUnfinished(earlier, throughDcim)
        val halfWritten = earlier.readBytes()
        Thread.sleep(3)
        val unread = temp.newFile("IMG_2.jpg").also { it.writeBytes(original) }
        leftUnfinished(unread, neighbour)
        val readable = unreadable(recordOf(store.interrupted().last()))
        Thread.sleep(3)
        val later = temp.newFile("IMG_3.jpg").also { it.writeBytes(original) }
        leftUnfinished(later, "content://docs/IMG_3.jpg")

        val today = writer.restoreUnfinished { uri -> open(if (uri == throughDcim) earlier else later) }

        // What came after the unread one is taken back; what came before it waits.
        assertEquals(listOf("IMG_3.jpg" to SafeWriter.Restored.Outcome.PUT_BACK, "IMG_1.jpg" to SafeWriter.Restored.Outcome.FAILED), today.map { it.name to it.outcome })
        assertEquals("the record of a later unfinished write cannot be read right now", today.last().failure?.message)
        assertArrayEquals(original, later.readBytes())
        assertArrayEquals(halfWritten, earlier.readBytes())

        readable()
        val nextStart = writer.restoreUnfinished { uri -> open(if (uri == throughDcim) earlier else unread) }
        assertEquals(listOf(SafeWriter.Restored.Outcome.PUT_BACK, SafeWriter.Restored.Outcome.PUT_BACK), nextStart.map { it.outcome })
        assertArrayEquals(original, earlier.readBytes())
        assertArrayEquals(original, unread.readBytes())
    }

    @Test
    fun `while the store cannot be looked through nothing is written to any file`() {
        val file = photo()
        leftUnfinished(file, throughDcim)
        val halfWritten = file.readBytes()
        assumeTrue(backups.setReadable(false))
        try {
            assumeTrue(backups.listFiles() == null) // not when the tests run as root

            val error = failure { writer.hasUnfinished(neighbour) }
            assertEquals("The unfinished writes cannot be looked up right now (The folder of safety copies cannot be read), so nothing was written to this file", error.message)
            assertEquals(emptyList<SafeWriter.Restored>(), writer.restoreUnfinished { open(file) })
            assertEquals(0, store.unreadable())
            store.sweep()
        } finally {
            backups.setReadable(true)
        }
        assertArrayEquals(halfWritten, file.readBytes())

        assertEquals(SafeWriter.Restored.Outcome.PUT_BACK, writer.restoreUnfinished { open(file) }.single().outcome)
        assertArrayEquals(original, file.readBytes())
    }

    @Test
    fun `a write that was taken back but whose copy will not go away still stands in the way`() {
        // While the copy is there the next start takes the write back once more – over whatever is written now.
        val file = photo()
        leftUnfinished(file, throughDcim)
        assumeTrue(backups.setWritable(false))
        try {
            val error = failure { withTarget(file) { writer.finishUnfinished(it, throughCamera) } }
            assumeTrue(theCopy().exists()) // not when the tests run as root

            assertEquals("An earlier write of a position to this file was settled, but its safety copy cannot be removed, so nothing new was written to it", error.message)
            assertArrayEquals(original, file.readBytes())
            assertTrue(File(backups, theCopy().name.replace(".data", ".seal")).exists())
        } finally {
            backups.setWritable(true)
        }
        assertTrue(writer.hasUnfinished(throughCamera))

        withTarget(file) { writer.finishUnfinished(it, throughCamera) }
        assertEquals(emptyList<String>(), backups.list()!!.toList())
    }

    @Test
    fun `a write whose mark could not be put down and that could not be taken back is still unfinished`() {
        // What sits where the mark belongs is not a mark: taken for one, the half-restored file
        // would pass for a verified write, and the next sweep would remove its copy.
        val file = photo()
        var writes = 0
        val error = failure {
            withTarget(file) { target ->
                // The write goes through, the mark does not, and the storage fails during the roll back.
                val flaky = Flaky(target, budget = edited.size + 300_000L, heals = false)
                writer.replace(Watched(flaky) { if (++writes == 1) blockTheMark() }, throughDcim, file.name) { editedCopy() }
            }
        }
        assertTrue(error.message, error.message!!.contains("Cannot record that the write is complete") && error.message!!.contains("could not be put back as it was yet"))
        assertFalse(file.readBytes().contentEquals(original))
        assertTrue(File(backups, theCopy().name.replace(".data", ".done")).isDirectory)

        val afterRestart = BackupStore(backups)
        assertFalse(afterRestart.interrupted().single().isCommitted)
        afterRestart.sweep()
        assertTrue(SafeWriter(afterRestart).hasUnfinished(throughCamera))

        assertEquals(SafeWriter.Restored.Outcome.PUT_BACK, SafeWriter(afterRestart).restoreUnfinished { open(file) }.single().outcome)
        assertArrayEquals(original, file.readBytes())
        assertEquals(emptyList<String>(), backups.list()!!.toList())
    }

    @Test
    fun `a write cut short by a kill is rolled back from the store`() {
        val file = photo()
        withTarget(file) { target ->
            val entry = store.open("uri", file.name, BackupStore.Kind.WHOLE_FILE)
            store.stage(entry) { target.copyTo(it) }
            store.stageResult(entry) { it.write(edited) }
            store.arm(entry)
            // The process dies while the new content is going in: the rest of the file is still the old one.
            target.writeFully(0, ByteBuffer.wrap(edited, 0, 250_000))
        }
        assertArrayEquals(edited.copyOf(250_000) + original.copyOfRange(250_000, 700_000), file.readBytes())

        val afterRestart = BackupStore(backups)
        withTarget(file) { SafeWriter(afterRestart).restore(it, afterRestart.interrupted().single()) }

        assertArrayEquals(original, file.readBytes())
    }

    @Test
    fun `a kill before the file is touched leaves nothing to roll back`() {
        val file = photo()
        withTarget(file) { target ->
            val entry = store.open("uri", file.name, BackupStore.Kind.WHOLE_FILE)
            store.stage(entry) { target.copyTo(it) }
        }

        assertTrue(BackupStore(backups).interrupted().isEmpty())
        assertArrayEquals(original, file.readBytes())
    }

    // ---- partial writes (videos) --------------------------------------------------------------

    private val patch = FilePatch(
        listOf(FilePatch.Write(100, ByteArray(40) { 0x55 }), FilePatch.Write(700_000, ByteArray(64) { 0x66 })),
        700_064,
    )

    @Test
    fun `patch changes the ranges, is verified and can be taken back`() {
        val file = photo()
        var verified = false

        val entry = withTarget(file) { writer.patch(it, "uri", file.name, plan = { patch }, verify = { verified = true }) }.entry

        assertTrue(verified)
        assertEquals(700_064, file.length())
        assertTrue(withTarget(file, patch::isAppliedTo))
        assertEquals(BackupStore.Kind.PATCH, entry.kind)
        assertTrue("only the changed ranges are saved, not the whole file", entry.data.length() < 1_000)

        withTarget(file) { writer.restore(it, entry) }
        assertArrayEquals(original, file.readBytes())
    }

    @Test
    fun `a patch that does not pass verification is rolled back`() {
        val file = photo()

        val error = failure {
            withTarget(file) { writer.patch(it, "uri", file.name, plan = { patch }, verify = { throw IOException("does not read back") }) }
        }

        assertTrue(error.message, error.message!!.contains("does not read back") && error.message!!.contains("was put back as it was"))
        assertArrayEquals(original, file.readBytes())
        assertEquals(emptyList<String>(), backups.list()!!.toList())
    }

    @Test
    fun `a patch that cannot be marked as complete is taken back at once`() {
        val file = photo()

        val error = failure {
            withTarget(file) { writer.patch(it, "uri", file.name, plan = { patch }, verify = { blockTheMark() }) }
        }

        assertTrue(error.message, error.message!!.contains("Cannot record that the write is complete") && error.message!!.contains("was put back as it was"))
        assertArrayEquals(original, file.readBytes())
        assertEquals(emptyList<String>(), backups.list()!!.toList())
    }

    @Test
    fun `a plan that fails leaves the file and the store untouched`() {
        val file = photo()

        failure { withTarget(file) { writer.patch(it, "uri", file.name, plan = { throw IOException("not a video") }) } }

        assertArrayEquals(original, file.readBytes())
        assertEquals(emptyList<String>(), backups.list()!!.toList())
    }

    @Test
    fun `a patch cut short halfway is rolled back from the store`() {
        val file = photo()

        failure { withTarget(file) { writer.patch(Flaky(it, budget = 50, heals = false), "uri", file.name, plan = { patch }) } }
        assertFalse(file.readBytes().contentEquals(original))

        val afterRestart = BackupStore(backups)
        withTarget(file) { SafeWriter(afterRestart).restore(it, afterRestart.interrupted().single()) }

        assertArrayEquals(original, file.readBytes())
    }

    // ---- undo, and a file that was changed after the write --------------------------------------

    /** Overwrites one byte of [file] at [offset] with a different value, as another writer would. */
    private fun changeByte(file: File, offset: Long) {
        java.io.RandomAccessFile(file, "rw").use { raf ->
            raf.seek(offset)
            val before = raf.read()
            raf.seek(offset)
            raf.write(before xor 0x01)
        }
    }

    private fun refusal(block: () -> Unit): FileChangedException =
        try {
            block()
            throw AssertionError("expected the undo to be refused")
        } catch (e: FileChangedException) {
            e
        }

    @Test
    fun `undo puts a replaced file back and leaves no safety copy behind`() {
        val file = photo()
        val done = withTarget(file) { writer.replace(it, "uri", file.name) { editedCopy() } }

        withTarget(file) { writer.undo(it, done) }

        assertArrayEquals(original, file.readBytes())
        assertEquals(emptyList<String>(), backups.list()!!.toList())
    }

    @Test
    fun `undo puts a patched file back`() {
        val file = photo()
        val done = withTarget(file) { writer.patch(it, "uri", file.name, plan = { patch }) }

        withTarget(file) { writer.undo(it, done) }

        assertArrayEquals(original, file.readBytes())
        assertEquals(emptyList<String>(), backups.list()!!.toList())
    }

    @Test
    fun `undo refuses a replaced file that was changed since and leaves it alone`() {
        val file = photo()
        val done = withTarget(file) { writer.replace(it, "uri", file.name) { editedCopy() } }
        changeByte(file, 650_000) // same size, one byte different: a date set by someone else
        val changed = file.readBytes()

        val error = refusal { withTarget(file) { writer.undo(it, done) } }

        assertTrue(error.message, error.message!!.contains("IMG_1.jpg was changed after the position was written"))
        assertArrayEquals(changed, file.readBytes())
        assertTrue("the write stays a finished one", done.entry.isCommitted)
        assertTrue(store.interrupted().isEmpty())
    }

    @Test
    fun `undo refuses a patched file whose rewritten part was changed since`() {
        val file = photo()
        val done = withTarget(file) { writer.patch(it, "uri", file.name, plan = { patch }) }
        changeByte(file, 700_010) // inside the second range the patch wrote
        val changed = file.readBytes()

        refusal { withTarget(file) { writer.undo(it, done) } }

        assertArrayEquals(changed, file.readBytes())
        assertTrue(done.entry.isCommitted)
    }

    @Test
    fun `undo refuses a patched file that has grown since`() {
        val grown = photo()
        val done = withTarget(grown) { writer.patch(it, "uri", grown.name, plan = { patch }) }
        grown.appendBytes(ByteArray(16))
        val changed = grown.readBytes()

        refusal { withTarget(grown) { writer.undo(it, done) } }

        assertArrayEquals(changed, grown.readBytes())
    }

    @Test
    fun `a change outside the rewritten parts of a patched file survives the undo`() {
        val file = photo()
        val done = withTarget(file) { writer.patch(it, "uri", file.name, plan = { patch }) }
        changeByte(file, 300_000) // untouched by the patch, so the undo does not write there either

        withTarget(file) { writer.undo(it, done) }

        val expected = original.copyOf().also { it[300_000] = (it[300_000].toInt() xor 0x01).toByte() }
        assertArrayEquals(expected, file.readBytes())
    }

    // A video with its header first and no room behind it: the position goes into a new header at
    // the end of the file, and the old one stays where it was as free space (see Mp4GpsWriter).

    private fun videoWithItsHeaderFirst(): File {
        fun header(vararg chunks: Long) = atom("moov", atom("mvhd", ByteArray(100)), trak(stco(*chunks)))
        val media = (ftyp.size + header(0).size).toLong() + 8
        return temp.newFile("VID_1.mp4").also { it.writeBytes(ftyp + header(media) + mdat) }
    }

    private fun positionWritten(file: File): SafeWriter.Done =
        withTarget(file) { writer.patch(it, "uri", file.name, plan = { target -> Mp4GpsWriter.plan(target, 52.2297, 21.0122) }) }

    @Test
    fun `undo refuses a video whose old header, left behind as free space, was changed since`() {
        val file = videoWithItsHeaderFirst()
        val done = positionWritten(file)
        val leftBehind = topLevel(file.readBytes()).single { it.type == "free" }
        // Well inside it: the undo would make these bytes the header the video is played by again.
        changeByte(file, leftBehind.offset + leftBehind.size / 2)
        val changed = file.readBytes()

        refusal { withTarget(file) { writer.undo(it, done) } }

        assertArrayEquals(changed, file.readBytes())
        assertEquals(listOf("ftyp", "free", "mdat", "moov"), topLevel(changed).map { it.type })
        assertTrue(done.entry.isCommitted)
    }

    @Test
    fun `undo of a video whose header was moved makes the old header the one in use again`() {
        val file = videoWithItsHeaderFirst()
        val before = file.readBytes()
        val done = positionWritten(file)
        assertEquals("+52.2297+021.0122/", withTarget(file) { Mp4GpsWriter.readLocation(it) })

        withTarget(file) { writer.undo(it, done) }

        assertArrayEquals(before, file.readBytes())
    }

    @Test
    fun `an undo cut short is finished from the store on the next start`() {
        val file = photo()
        val done = withTarget(file) { writer.replace(it, "uri", file.name) { editedCopy() } }

        val error = failure { withTarget(file) { writer.undo(Flaky(it, budget = 300_000, heals = false), done) } }
        assertTrue(error.message, error.message!!.contains("restores it the next time it starts"))
        assertFalse(file.readBytes().contentEquals(original))

        val afterRestart = BackupStore(backups)
        withTarget(file) { SafeWriter(afterRestart).restore(it, afterRestart.interrupted().single()) }
        assertArrayEquals(original, file.readBytes())
    }

    @Test
    fun `an undo that was cut short is finished by settling the file, and then needs no second go`() {
        // The app goes on running; the user presses Undo once more. Before anything is written
        // to the file its unfinished writes are settled - and this undo is one of them.
        for (video in listOf(false, true)) {
            backups.deleteRecursively()
            val file = temp.newFile().also { it.writeBytes(original) }
            val done = withTarget(file) {
                if (video) writer.patch(it, throughDcim, file.name, plan = { patch }) else writer.replace(it, throughDcim, file.name) { editedCopy() }
            }
            assertFalse(writer.undoFinished(done))
            failure { withTarget(file) { writer.undo(Flaky(it, budget = 20, heals = false), done) } }
            assertNull(writer.undoOutcome(done))
            assertFalse("not while the entry is still there", writer.undoFinished(done))

            withTarget(file) { writer.finishUnfinished(it, throughCamera) }

            assertArrayEquals(original, file.readBytes())
            assertEquals(SafeWriter.UndoOutcome.UNDONE, writer.undoOutcome(done))
            assertTrue(writer.undoFinished(done))
            // Asked now, the undo itself would call the file changed.
            refusal { withTarget(file) { writer.undo(it, done) } }
        }
    }

    @Test
    fun `an undo finished by another writer, with the screen that asked for it closed, is known to be finished`() {
        val file = photo()
        val done = withTarget(file) { writer.replace(it, throughDcim, file.name) { editedCopy() } }
        failure { withTarget(file) { writer.undo(Flaky(it, budget = 300_000, heals = false), done) } }

        // The Timeline part, before a write of its own to this photo: its own writer, over the same store.
        withTarget(file) { SafeWriter(BackupStore(backups)).finishUnfinished(it, throughCamera) }
        assertArrayEquals(original, file.readBytes())
        // Whatever is done to the file from here on does not change what became of the undo.
        file.writeBytes(another)

        assertFalse(done.entry.isArmed)
        assertTrue("known without the entry, and without opening the file", writer.undoFinished(done))
    }

    private fun lost(block: () -> Unit): UndoLostException =
        try {
            block()
            throw AssertionError("expected the undo to be lost")
        } catch (e: UndoLostException) {
            e
        }

    @Test
    fun `an undo that could only be settled by completing the write did not happen`() {
        val file = photo()
        val done = withTarget(file) { writer.patch(it, throughDcim, file.name, plan = { patch }) }
        failure { withTarget(file) { writer.undo(Flaky(it, budget = 20, heals = false), done) } }
        val saved = done.entry.data.readBytes()
        done.entry.data.writeBytes(saved.copyOf(saved.size - 1))

        withTarget(file) { writer.finishUnfinished(it, throughCamera) }
        assertTrue(withTarget(file, patch::isAppliedTo))

        assertEquals(SafeWriter.UndoOutcome.COMPLETED, writer.undoOutcome(done))
        val error = lost { writer.undoFinished(done) }
        assertEquals("The copy of the original of IMG_1.jpg is damaged, so the position could not be taken out again and stays in the file", error.message)
    }

    @Test
    fun `an undo whose write had to be given up can never be finished`() {
        val file = photo()
        val done = withTarget(file) { keeping.replace(it, throughDcim, file.name) { editedCopy() } }
        failure { withTarget(file) { keeping.undo(Flaky(it, budget = 300_000, heals = false), done) } }
        file.writeBytes(another) // another photo was put in its place

        val error = failure { withTarget(file) { keeping.finishUnfinished(it, throughCamera) } }
        assertTrue(error.message, error.message!!.contains("replaced with another one"))

        assertEquals(SafeWriter.UndoOutcome.GIVEN_UP, keeping.undoOutcome(done))
        assertTrue(lost { keeping.undoFinished(done) }.message!!.contains("could not be finished"))
        assertArrayEquals(another, file.readBytes())
    }

    @Test
    fun `an undo whose copy went with a later write is lost, and said to be`() {
        val file = photo()
        val first = withTarget(file) { writer.replace(it, throughDcim, file.name) { editedCopy() } }
        // The next verified write clears the copies of the ones before it.
        withTarget(file) { writer.replace(it, throughDcim, file.name) { temp.newFile().also { out -> out.writeBytes(another) } } }

        assertFalse(first.entry.isArmed)
        assertEquals("The safety copy of IMG_1.jpg is gone, so there is nothing to undo", lost { writer.undoFinished(first) }.message)
    }

    @Test
    fun `what is settled at the start of the app is kept the same way`() {
        val file = photo()
        val done = withTarget(file) { writer.replace(it, throughDcim, file.name) { editedCopy() } }
        failure { withTarget(file) { writer.undo(Flaky(it, budget = 300_000, heals = false), done) } }

        SafeWriter(BackupStore(backups)).restoreUnfinished { open(file) }

        assertArrayEquals(original, file.readBytes())
        assertEquals(SafeWriter.UndoOutcome.UNDONE, writer.undoOutcome(done))
    }

    @Test
    fun `what became of one undo says nothing about the next write to the same file`() {
        val file = photo()
        val first = withTarget(file) { writer.replace(it, throughDcim, file.name) { editedCopy() } }
        failure { withTarget(file) { writer.undo(Flaky(it, budget = 300_000, heals = false), first) } }
        withTarget(file) { writer.finishUnfinished(it, throughDcim) }
        assertTrue(writer.undoFinished(first))

        val second = withTarget(file) { writer.replace(it, throughDcim, file.name) { editedCopy() } }

        assertNull(writer.undoOutcome(second))
        assertFalse("this one is still to be undone", writer.undoFinished(second))
        withTarget(file) { writer.undo(it, second) }
        assertArrayEquals(original, file.readBytes())
    }

    @Test
    fun `and so is what has to be given up then`() {
        val file = photo()
        val done = withTarget(file) { keeping.replace(it, throughDcim, file.name) { editedCopy() } }
        failure { withTarget(file) { keeping.undo(Flaky(it, budget = 300_000, heals = false), done) } }
        file.writeBytes(another)

        val restored = keeping.restoreUnfinished { open(file) }.single()

        assertEquals(SafeWriter.Restored.Outcome.REPLACED, restored.outcome)
        assertEquals(SafeWriter.UndoOutcome.GIVEN_UP, writer.undoOutcome(done))
    }

    // ---- a copy that is damaged, and a file that is no longer the same ---------------------------

    private val recovered: File by lazy { temp.newFolder("recovered") }

    /** A writer that puts the copies it gives up where the user reaches them, as the app does. */
    private val keeping by lazy { SafeWriter(store, setAside = { name, copy -> File(recovered, name).also { copy.copyTo(it) } }) }

    /** Of a length the write could have left the photo with, and with the content of neither version. */
    private val another = ByteArray(700_050) { (it * 3 % 247).toByte() }

    private fun theCopy(): File = File(backups, backups.list()!!.single { it.endsWith(".data") })

    @Test
    fun `the copy is not put back over another file that was put in its place`() {
        // The photo was left half-written; before the app starts again the user copies another
        // photo over it, under the same name.
        val file = photo()
        leftUnfinished(file, throughDcim)
        file.writeBytes(another)

        val restored = keeping.restoreUnfinished { open(file) }.single()

        assertEquals(SafeWriter.Restored.Outcome.REPLACED, restored.outcome)
        assertArrayEquals("the file there now is left alone", another, file.readBytes())
        assertEquals(File(recovered, "IMG_1.jpg"), restored.kept)
        assertArrayEquals("the original is kept for the user", original, restored.kept!!.readBytes())
        // The original is whole, so what the write was to leave is of no use to anybody.
        assertEquals(null, restored.rewritten)
        assertEquals(listOf("IMG_1.jpg"), recovered.list()!!.toList())
        assertEquals(emptyList<String>(), backups.list()!!.toList())
    }

    @Test
    fun `the copy of a replaced file stays in the store until it can be set aside`() {
        val file = photo()
        leftUnfinished(file, throughDcim)
        file.writeBytes(another)

        val today = writer.restoreUnfinished { open(file) }.single() // nowhere to put it today
        assertEquals(SafeWriter.Restored.Outcome.FAILED, today.outcome)
        assertTrue(today.failure is FileReplacedException)
        assertArrayEquals(another, file.readBytes())
        assertArrayEquals(original, theCopy().readBytes())

        assertEquals(SafeWriter.Restored.Outcome.REPLACED, keeping.restoreUnfinished { open(file) }.single().outcome)
        assertArrayEquals(another, file.readBytes())
    }

    @Test
    fun `a damaged copy is not written over the file`() {
        val file = photo()
        leftUnfinished(file, throughDcim)
        val halfWritten = file.readBytes()
        // As long as it was, one byte different: read back after a restore it would pass for the original.
        val damaged = original.copyOf().also { it[350_000] = (it[350_000] + 1).toByte() }
        theCopy().writeBytes(damaged)

        val restored = keeping.restoreUnfinished { open(file) }.single()

        assertEquals(SafeWriter.Restored.Outcome.DAMAGED, restored.outcome)
        assertArrayEquals(halfWritten, file.readBytes())
        assertArrayEquals("what is left of the copy is kept for the user", damaged, restored.kept!!.readBytes())
        // The rewritten photo is whole, and with the original damaged it is the only whole one.
        assertEquals(File(recovered, "rewritten_IMG_1.jpg"), restored.rewritten)
        assertArrayEquals(edited, restored.rewritten!!.readBytes())
        assertEquals(
            " What is left of the copy of the original was kept as ${File(recovered, "IMG_1.jpg").path}." +
                " The file as the write was to leave it was kept as ${File(recovered, "rewritten_IMG_1.jpg").path}.",
            restored.note,
        )
        assertEquals(emptyList<String>(), backups.list()!!.toList())
    }

    private fun theResult(): File = File(backups, backups.list()!!.single { it.endsWith(".new") })

    @Test
    fun `with the rewritten photo damaged the copy of the original is kept whole and called so`() {
        val file = photo()
        leftUnfinished(file, throughDcim)
        val halfWritten = file.readBytes()
        theResult().writeBytes(edited.copyOf(600_000))

        val restored = keeping.restoreUnfinished { open(file) }.single()

        // Without the other whole file a half-written photo cannot be told from another one, so nothing is written.
        assertEquals(SafeWriter.Restored.Outcome.DAMAGED, restored.outcome)
        assertArrayEquals(halfWritten, file.readBytes())
        assertArrayEquals(original, restored.kept!!.readBytes())
        assertEquals(null, restored.rewritten)
        assertEquals(" The copy of the original was kept as ${File(recovered, "IMG_1.jpg").path}.", restored.note)
        assertEquals(listOf("IMG_1.jpg"), recovered.list()!!.toList())
        assertEquals(emptyList<String>(), backups.list()!!.toList())
    }

    @Test
    fun `with both damaged what is left of each is kept, and neither is passed off as whole`() {
        // The photo is half-written, and each of the two may hold a part of it the other lacks.
        val file = photo()
        leftUnfinished(file, throughDcim)
        val halfWritten = file.readBytes()
        theCopy().writeBytes(original.copyOf(100))
        theResult().writeBytes(edited.copyOf(600_000))

        val restored = keeping.restoreUnfinished { open(file) }.single()

        assertEquals(SafeWriter.Restored.Outcome.DAMAGED, restored.outcome)
        assertArrayEquals(halfWritten, file.readBytes())
        assertArrayEquals(original.copyOf(100), restored.kept!!.readBytes())
        assertArrayEquals(edited.copyOf(600_000), restored.rewritten!!.readBytes())
        assertEquals(
            " What is left of the copy of the original was kept as ${File(recovered, "IMG_1.jpg").path}." +
                " What is left of the file as the write was to leave it was kept as ${File(recovered, "rewritten_IMG_1.jpg").path}.",
            restored.note,
        )
        assertEquals(listOf("IMG_1.jpg", "rewritten_IMG_1.jpg"), recovered.list()!!.sorted())
        assertEquals(emptyList<String>(), backups.list()!!.toList())
    }

    @Test
    fun `a photo that already is what its whole copy holds needs nothing done`() {
        // Killed before the first byte went in; what was to be written got damaged since.
        val untouched = photo()
        leftUnfinished(untouched, throughDcim)
        untouched.writeBytes(original)
        theResult().writeBytes(edited.copyOf(600_000))

        assertEquals(SafeWriter.Restored.Outcome.PUT_BACK, keeping.restoreUnfinished { open(untouched) }.single().outcome)

        assertArrayEquals(original, untouched.readBytes())
        assertEquals(emptyList<String>(), backups.list()!!.toList())
        assertTrue(recovered.list()!!.isEmpty())
    }

    @Test
    fun `a photo that was written out whole stays so when the copy of its original is damaged`() {
        // Killed after the last byte, before the mark. There is nothing whole to put back, and nothing missing in the file.
        val file = photo()
        leftUnfinished(file, throughDcim)
        file.writeBytes(edited)
        theCopy().writeBytes(original.copyOf(123_456))

        val restored = keeping.restoreUnfinished { open(file) }.single()

        assertEquals(SafeWriter.Restored.Outcome.COMPLETED, restored.outcome)
        assertArrayEquals(edited, file.readBytes())
        assertEquals(emptyList<String>(), backups.list()!!.toList())
        assertTrue(recovered.list()!!.isEmpty())
    }

    // ---- the copy of the original is not damaged but gone ------------------------------------------

    @Test
    fun `with the copy of the original gone the rewritten photo is kept for the user, not swept away`() {
        // The photo was left half-written, and the copy that would put it back is no longer there.
        // What the write was to leave is then the only whole photo there is.
        val file = photo()
        leftUnfinished(file, throughDcim)
        val halfWritten = file.readBytes()
        assertTrue(theCopy().delete())
        store.sweep() // as every start of the app does, and it used to take the rest of the entry

        val restored = keeping.restoreUnfinished { open(file) }.single()

        assertEquals(SafeWriter.Restored.Outcome.DAMAGED, restored.outcome)
        assertArrayEquals("nothing is written over the file", halfWritten, file.readBytes())
        assertNull(restored.kept)
        assertEquals(File(recovered, "rewritten_IMG_1.jpg"), restored.rewritten)
        assertArrayEquals(edited, restored.rewritten!!.readBytes())
        assertEquals(
            " The copy of the original is gone. The file as the write was to leave it was kept as ${File(recovered, "rewritten_IMG_1.jpg").path}.",
            restored.note,
        )
        assertEquals(listOf("rewritten_IMG_1.jpg"), recovered.list()!!.toList())
        assertEquals(emptyList<String>(), backups.list()!!.toList())
        assertTrue(keeping.restoreUnfinished { open(file) }.isEmpty())
    }

    @Test
    fun `a photo that was written out whole needs nothing done when the copy of its original is gone`() {
        val file = photo()
        leftUnfinished(file, throughDcim)
        file.writeBytes(edited)
        assertTrue(theCopy().delete())

        val restored = keeping.restoreUnfinished { open(file) }.single()

        assertEquals(SafeWriter.Restored.Outcome.COMPLETED, restored.outcome)
        assertArrayEquals(edited, file.readBytes())
        assertEquals(emptyList<String>(), backups.list()!!.toList())
        assertTrue(recovered.list()!!.isEmpty())
    }

    @Test
    fun `the rewritten photo of a lost copy stays in the store until it can be set aside`() {
        val file = photo()
        leftUnfinished(file, throughDcim)
        assertTrue(theCopy().delete())

        val today = writer.restoreUnfinished { open(file) }.single() // nowhere to put it today

        assertEquals(SafeWriter.Restored.Outcome.FAILED, today.outcome)
        assertTrue(today.failure is DamagedBackupException)
        assertArrayEquals(edited, theResult().readBytes())
        store.sweep()
        assertArrayEquals(edited, theResult().readBytes())

        assertEquals(SafeWriter.Restored.Outcome.DAMAGED, keeping.restoreUnfinished { open(file) }.single().outcome)
        assertArrayEquals(edited, File(recovered, "rewritten_IMG_1.jpg").readBytes())
    }

    @Test
    fun `with the copy gone and the rewritten photo damaged what is left of it is kept, and called no more than that`() {
        // Damaged is not empty: it may hold the part of the photo that the half-written file lacks,
        // and with the copy of the original gone there is nothing else that could.
        val file = photo()
        leftUnfinished(file, throughDcim)
        val halfWritten = file.readBytes()
        assertTrue(theCopy().delete())
        theResult().writeBytes(edited.copyOf(600_000))

        val restored = keeping.restoreUnfinished { open(file) }.single()

        assertEquals(SafeWriter.Restored.Outcome.DAMAGED, restored.outcome)
        assertArrayEquals(halfWritten, file.readBytes())
        assertNull(restored.kept)
        assertEquals(File(recovered, "rewritten_IMG_1.jpg"), restored.rewritten)
        assertArrayEquals(edited.copyOf(600_000), restored.rewritten!!.readBytes())
        assertEquals(
            " The copy of the original is gone. What is left of the file as the write was to leave it was kept as ${File(recovered, "rewritten_IMG_1.jpg").path}.",
            restored.note,
        )
        assertEquals(listOf("rewritten_IMG_1.jpg"), recovered.list()!!.toList())
        assertEquals(emptyList<String>(), backups.list()!!.toList())
        assertTrue(keeping.restoreUnfinished { open(file) }.isEmpty())
    }

    @Test
    fun `what is left of a damaged rewritten photo stays in the store until it can be set aside`() {
        val file = photo()
        leftUnfinished(file, throughDcim)
        assertTrue(theCopy().delete())
        theResult().writeBytes(edited.copyOf(600_000))

        val today = writer.restoreUnfinished { open(file) }.single() // nowhere to put it today

        assertEquals(SafeWriter.Restored.Outcome.FAILED, today.outcome)
        assertArrayEquals(edited.copyOf(600_000), theResult().readBytes())
        store.sweep()
        assertArrayEquals(edited.copyOf(600_000), theResult().readBytes())
    }

    @Test
    fun `with the copy gone and nothing kept beside it there is nothing to keep, and the write is given up`() {
        val file = photo()
        leftUnfinished(file, throughDcim)
        val halfWritten = file.readBytes()
        assertTrue(theCopy().delete())
        assertTrue(theResult().delete())

        val restored = keeping.restoreUnfinished { open(file) }.single()

        assertEquals(SafeWriter.Restored.Outcome.DAMAGED, restored.outcome)
        assertArrayEquals(halfWritten, file.readBytes())
        assertNull(restored.kept)
        assertNull(restored.rewritten)
        assertEquals(" The copy of the original is gone.", restored.note)
        assertTrue(recovered.list()!!.isEmpty())
        assertEquals(emptyList<String>(), backups.list()!!.toList())
    }

    @Test
    fun `before the next write a write whose copy is gone is given up, and then stands in nobody's way`() {
        val file = photo()
        leftUnfinished(file, throughDcim)
        assertTrue(theCopy().delete())
        assertTrue("the file may be half-written, so nothing may be written to it yet", keeping.hasUnfinished(throughCamera))

        val error = failure { withTarget(file) { keeping.finishUnfinished(it, throughCamera) } }

        assertTrue(error.message, error.message!!.contains("The copy of the original is gone."))
        assertTrue(error.message, error.message!!.contains("The file as the write was to leave it was kept as ${File(recovered, "rewritten_IMG_1.jpg").path}"))
        assertFalse(keeping.hasUnfinished(throughCamera))
        withTarget(file) { keeping.finishUnfinished(it, throughCamera) }
    }

    /** Two unfinished writes to [file], of which the later one has lost its copy of the original. Returns the earlier and the later. */
    private fun theLaterOneLostItsCopy(file: File): Pair<BackupStore.Entry, BackupStore.Entry> {
        twoUnfinishedWrites(file)
        val (earlier, later) = store.interrupted()
        assertTrue(later.data.delete())
        return earlier to later
    }

    /** Has the seal of [entry] become one that will not go. The entry is given up by then, so nobody reads it again. */
    private fun sealWillNotGo(entry: BackupStore.Entry) {
        val seal = File(backups, "${entry.id}.seal")
        if (seal.isFile) assertTrue(seal.delete() && File(seal, "stuck").mkdirs())
    }

    @Test
    fun `a write that was given up and cannot be removed is put in quarantine, and is over`() {
        // Left an unfinished write, it would be given up once more at every start and before
        // every write, each time with another copy for the user, and nothing could be written.
        val file = photo()
        val (earlier, later) = theLaterOneLostItsCopy(file)
        val keptFor = ArrayList<String>()
        val stuck = SafeWriter(store, setAside = { name, _ ->
            keptFor += name
            if (keptFor.size == 1) sealWillNotGo(later)
            File(recovered, name)
        })

        val restored = stuck.restoreUnfinished { open(file) }

        // Settled, so the earlier write had its turn; the file is not one it knows.
        assertEquals(listOf(SafeWriter.Restored.Outcome.DAMAGED, SafeWriter.Restored.Outcome.REPLACED), restored.map { it.outcome })
        assertEquals(listOf("rewritten_IMG_1.jpg", "IMG_1.jpg"), keptFor)
        assertEquals(listOf("${later.id}.held"), quarantined())
        assertFalse(File(backups, "${earlier.id}.meta").exists())
        assertTrue(stuck.restoreUnfinished { open(file) }.isEmpty())
        withTarget(file) { stuck.finishUnfinished(it, throughCamera) }
        assertEquals("nothing is set aside twice", 2, keptFor.size)
    }

    @Test
    fun `before the next write one that was given up and cannot be removed stands in the way only once`() {
        val file = photo()
        leftUnfinished(file, throughDcim)
        val entry = store.interrupted().single()
        assertTrue(File(backups, "${entry.id}.part/stuck").mkdirs()) // the copy cannot go back under that name
        theCopy().writeBytes(byteArrayOf(4, 5, 6))

        val error = failure { withTarget(file) { keeping.finishUnfinished(it, throughCamera) } }

        assertTrue(error.message, error.message!!.contains("What is left of the copy of the original was kept as"))
        assertEquals(listOf("${entry.id}.held"), quarantined())
        assertFalse(keeping.hasUnfinished(throughCamera))
        withTarget(file) { keeping.finishUnfinished(it, throughCamera) }
    }

    @Test
    fun `a write that can neither be removed nor marked is not over, and earlier ones wait`() {
        val file = photo()
        val (earlier, later) = theLaterOneLostItsCopy(file)
        val halfWritten = file.readBytes()
        val seal = File(backups, "${later.id}.seal")
        val sealed = seal.readBytes()
        val inPlaceOfTheMark = File(backups, "${later.id}.held") // a folder is not a mark
        assertTrue(inPlaceOfTheMark.mkdir())
        val stuck = SafeWriter(store, setAside = { name, _ -> sealWillNotGo(later); File(recovered, name) })

        val restored = stuck.restoreUnfinished { open(file) }.single()

        assertEquals(SafeWriter.Restored.Outcome.FAILED, restored.outcome)
        assertTrue(restored.failure is DamagedBackupException)
        assertEquals(listOf(earlier.id, later.id), store.interrupted().map { it.id })
        assertArrayEquals(halfWritten, file.readBytes())
        // What was set aside may be the only whole photo there is: where it went is said all the same.
        assertEquals(File(recovered, "rewritten_IMG_1.jpg"), restored.rewritten)
        assertTrue(restored.note, restored.note.endsWith("The file as the write was to leave it was kept as ${restored.rewritten!!.path}."))

        fun sealAsItWas() {
            assertTrue(seal.deleteRecursively())
            seal.writeBytes(sealed)
        }
        // So it is before the next write, which is still refused.
        sealAsItWas()
        val error = failure { withTarget(file) { stuck.finishUnfinished(it, throughCamera) } }
        assertTrue(error.message, error.message!!.contains("is still unfinished"))
        assertTrue(error.message, error.message!!.endsWith(restored.note))
        assertEquals(2, store.interrupted().size)

        // Once the entry goes, both writes are settled, the later one first.
        sealAsItWas()
        assertTrue(inPlaceOfTheMark.delete())
        assertEquals(
            listOf(SafeWriter.Restored.Outcome.DAMAGED, SafeWriter.Restored.Outcome.REPLACED),
            keeping.restoreUnfinished { open(file) }.map { it.outcome },
        )
        assertEquals(emptyList<String>(), backups.list()!!.toList())
    }

    @Test
    fun `a new copy that has lost its seal is not taken for one of an earlier version`() {
        // Without the seal nobody can tell whether the copy is still what was put away – and it is not.
        val file = photo()
        leftUnfinished(file, throughDcim)
        val halfWritten = file.readBytes()
        assertTrue(File(backups, theCopy().name.replace(".data", ".seal")).delete())
        val damaged = original.copyOf().also { it[350_000] = (it[350_000] + 1).toByte() }
        theCopy().writeBytes(damaged)

        assertTrue(failure { withTarget(file) { writer.restore(it, store.interrupted().single()) } } is DamagedBackupException)
        val restored = keeping.restoreUnfinished { open(file) }.single()

        assertEquals(SafeWriter.Restored.Outcome.DAMAGED, restored.outcome)
        assertArrayEquals(halfWritten, file.readBytes())
        assertArrayEquals(damaged, restored.kept!!.readBytes())
        // Nothing vouches for the rewritten photo either: it is kept, and called no more than what is left of one.
        assertArrayEquals(edited, restored.rewritten!!.readBytes())
        assertTrue(restored.note, restored.note.endsWith(" What is left of the file as the write was to leave it was kept as ${File(recovered, "rewritten_IMG_1.jpg").path}."))
    }

    @Test
    fun `a copy that was cut short is not written over the file either`() {
        val file = photo()
        leftUnfinished(file, throughDcim)
        val halfWritten = file.readBytes()
        theCopy().writeBytes(original.copyOf(123_456))

        val error = failure { withTarget(file) { writer.restore(it, store.interrupted().single()) } }

        assertTrue(error is DamagedBackupException)
        assertArrayEquals(halfWritten, file.readBytes())
    }

    @Test
    fun `before the next write a write to a replaced file is given up and the message says where the copy is`() {
        val file = photo()
        leftUnfinished(file, throughDcim)
        file.writeBytes(another)

        // Without anywhere to put the copy it stays, and so nothing may be written.
        val stuck = failure { withTarget(file) { writer.finishUnfinished(it, throughCamera) } }
        assertTrue(stuck.message, stuck.message!!.contains("is still unfinished"))
        assertEquals(1, store.interrupted().size)

        val error = failure { withTarget(file) { keeping.finishUnfinished(it, throughCamera) } }
        assertTrue(error.message, error.message!!.contains("has been replaced with another one"))
        assertTrue(error.message, error.message!!.contains("The copy of the original was kept as ${File(recovered, "IMG_1.jpg").path}"))
        assertArrayEquals(another, file.readBytes())
        assertArrayEquals(original, File(recovered, "IMG_1.jpg").readBytes())
        assertTrue(store.interrupted().isEmpty())

        // The next attempt finds nothing in the way.
        withTarget(file) { keeping.finishUnfinished(it, throughCamera) }
        assertArrayEquals(another, file.readBytes())
    }

    @Test
    fun `before the next write a write with a damaged copy is given up and the message says so`() {
        val file = photo()
        leftUnfinished(file, throughDcim)
        val halfWritten = file.readBytes()
        theCopy().writeBytes(original.copyOf(123_456))

        val error = failure { withTarget(file) { keeping.finishUnfinished(it, throughCamera) } }

        assertTrue(error.message, error.message!!.contains("the safety copy is damaged"))
        // Not called a copy of the original: it no longer is one.
        assertTrue(error.message, error.message!!.contains("What is left of the copy of the original was kept as ${File(recovered, "IMG_1.jpg").path}"))
        assertTrue(error.message, error.message!!.contains("The file as the write was to leave it was kept as ${File(recovered, "rewritten_IMG_1.jpg").path}"))
        assertArrayEquals(halfWritten, file.readBytes())
        assertTrue(store.interrupted().isEmpty())
    }

    // ---- the same for a video, of which only the changed ranges are kept ---------------------------

    /** A patch cut short in its second range, with a roll back that failed too. */
    private fun patchLeftUnfinished(file: File) {
        failure { withTarget(file) { writer.patch(Flaky(it, budget = 50, heals = false), throughDcim, file.name, plan = { patch }) } }
        assertEquals(1, store.interrupted().size)
        assertEquals(700_010, file.length())
    }

    private fun quarantined(): List<String> = backups.list()!!.filter { it.endsWith(".held") }

    @Test
    fun `a video is not patched back when another file was put in its place`() {
        val file = photo()
        patchLeftUnfinished(file)
        val saved = theCopy().readBytes()
        file.writeBytes(another)

        val restored = keeping.restoreUnfinished { open(file) }.single()

        assertEquals(SafeWriter.Restored.Outcome.REPLACED, restored.outcome)
        assertEquals("a saved patch is of no use to the user", null, restored.kept)
        assertEquals(" What the app had saved of the file is kept in its own storage.", restored.note)
        assertArrayEquals(another, file.readBytes())
        assertTrue(recovered.list()!!.isEmpty())
        // Nothing of it is thrown away, and it no longer stands in the way of anything.
        assertEquals(1, quarantined().size)
        assertArrayEquals(saved, theCopy().readBytes())
        assertTrue(store.interrupted().isEmpty())
        assertFalse(keeping.hasUnfinished(throughCamera))
        store.sweep()
        assertArrayEquals(saved, theCopy().readBytes())
    }

    @Test
    fun `another video with the same bytes where the header is patched is left alone`() {
        // The ranges the patch writes are a few bytes of a header, and two videos can agree in
        // those. What tells them apart is everything else.
        val file = photo()
        patchLeftUnfinished(file)
        val halfWritten = file.readBytes()
        val other = ByteArray(halfWritten.size) { (it * 5 % 241).toByte() }
        halfWritten.copyInto(other, 100, 100, 140)
        halfWritten.copyInto(other, 700_000, 700_000, 700_010)
        file.writeBytes(other)
        val entry = store.interrupted().single()
        assertTrue("the ranges alone would pass", withTarget(file) { FilePatch.readFrom(entry.result.inputStream()).isUnderWay(it, FilePatch.readFrom(entry.data.inputStream())) })

        assertTrue(failure { withTarget(file) { writer.restore(it, entry) } } is FileReplacedException)
        val restored = keeping.restoreUnfinished { open(file) }.single()

        assertEquals(SafeWriter.Restored.Outcome.REPLACED, restored.outcome)
        assertArrayEquals(other, file.readBytes())
        assertEquals(1, quarantined().size)
    }

    @Test
    fun `one byte of the rest of a video is enough to tell another file`() {
        // The first byte, the last one the write leaves alone, the neighbours of the first range,
        // and one from the middle of the file that the sample looks at – it does not look at all.
        val sampled = ContentSample.windows(700_000)[32].first.toInt()
        for (position in listOf(0, 99, 140, sampled, 699_999)) {
            backups.deleteRecursively()
            val file = temp.newFile().also { it.writeBytes(original) }
            patchLeftUnfinished(file)
            changeByte(file, position.toLong())
            val found = file.readBytes()

            assertEquals("byte $position", SafeWriter.Restored.Outcome.REPLACED, keeping.restoreUnfinished { open(file) }.single().outcome)

            assertArrayEquals(found, file.readBytes())
        }
    }

    @Test
    fun `a video that grew or shrank beyond what the write can leave is another file`() {
        for (size in listOf(699_999, 700_065)) {
            backups.deleteRecursively()
            val file = temp.newFile().also { it.writeBytes(original) }
            patchLeftUnfinished(file)
            file.writeBytes(file.readBytes().copyOf(size))
            val found = file.readBytes()

            assertEquals("$size bytes", SafeWriter.Restored.Outcome.REPLACED, keeping.restoreUnfinished { open(file) }.single().outcome)

            assertArrayEquals(found, file.readBytes())
        }
    }

    @Test
    fun `a byte in the patched ranges that neither version has is not written over`() {
        // Whoever put it there, it is not from this write: the ranges are held against both patches while both are whole.
        val file = photo()
        patchLeftUnfinished(file)
        changeByte(file, 120)
        val found = file.readBytes()

        val restored = keeping.restoreUnfinished { open(file) }.single()

        assertEquals(SafeWriter.Restored.Outcome.REPLACED, restored.outcome)
        assertArrayEquals(found, file.readBytes())
        assertEquals(1, quarantined().size)
    }

    @Test
    fun `with the copy of the original ranges damaged a video is completed instead`() {
        // The video is the one written to, as the rest of it shows, and what was being written is whole.
        // That makes a whole video of it, which what is left of the copy cannot.
        val file = photo()
        patchLeftUnfinished(file)
        val saved = theCopy().readBytes()
        theCopy().writeBytes(saved.copyOf().also { it[saved.size - 1] = (it[saved.size - 1] + 1).toByte() })

        val restored = keeping.restoreUnfinished { open(file) }.single()

        assertEquals(SafeWriter.Restored.Outcome.COMPLETED, restored.outcome)
        assertTrue(withTarget(file, patch::isAppliedTo))
        assertArrayEquals(original, file.readBytes().copyOf(700_000).also { ByteArray(40) { 0 }.copyInto(it, 100); original.copyInto(it, 100, 100, 140) })
        assertEquals(emptyList<String>(), backups.list()!!.toList())
    }

    @Test
    fun `with the copy of the original ranges gone a video is completed as well`() {
        // Gone, not damaged: the entry used to stop counting as an unfinished write, and the
        // video stayed as the write was cut short.
        val file = photo()
        patchLeftUnfinished(file)
        assertTrue(theCopy().delete())
        store.sweep()

        val restored = keeping.restoreUnfinished { open(file) }.single()

        assertEquals(SafeWriter.Restored.Outcome.COMPLETED, restored.outcome)
        assertTrue(withTarget(file, patch::isAppliedTo))
        assertEquals(emptyList<String>(), backups.list()!!.toList())
    }

    /** Has the only entry of the store say that the version of the app before this one made it. */
    private fun madeByTheVersionBefore() {
        val record = File(backups, backups.list()!!.single { it.endsWith(".meta") })
        val text = record.readText()
        record.writeText(text.replace(Regex("format=\\d+"), "format=2"))
        assertFalse(text == record.readText())
        assertFalse(store.interrupted().single().lossIsCertain)
    }

    /** A video whose write was undone by the version of the app before this one, closed on removing the entry: the copy went first. */
    private fun undoneAndClosedOnRemoving(file: File) {
        val done = withTarget(file) { writer.patch(it, throughDcim, file.name, plan = { patch }) }
        store.reopen(done.entry)
        withTarget(file) { writer.restore(it, done.entry) }
        assertArrayEquals(original, file.readBytes())
        madeByTheVersionBefore()
        assertTrue(done.entry.data.delete())
        assertEquals(listOf("meta", "new", "seal"), backups.list()!!.map { it.substringAfter('.') }.sorted())
    }

    @Test
    fun `a position that was undone does not come back with a new version of the app`() {
        // What is left looks like a write that lost its copy. Completed, it would put the
        // position back into a video its owner had taken it out of.
        val file = photo()
        undoneAndClosedOnRemoving(file)

        val restored = keeping.restoreUnfinished { open(file) }.single()

        assertArrayEquals(original, file.readBytes())
        assertEquals(SafeWriter.Restored.Outcome.DAMAGED, restored.outcome)
        assertEquals(" What the app had saved of the file is kept in its own storage.", restored.note)
        assertEquals(1, quarantined().size)
        assertTrue("it is reported once", keeping.restoreUnfinished { open(file) }.isEmpty())
    }

    @Test
    fun `nor is a half-written video completed when nobody can tell whether it was undone`() {
        val file = photo()
        patchLeftUnfinished(file)
        val halfWritten = file.readBytes()
        madeByTheVersionBefore()
        assertTrue(theCopy().delete())

        assertEquals(SafeWriter.Restored.Outcome.DAMAGED, keeping.restoreUnfinished { open(file) }.single().outcome)

        assertArrayEquals(halfWritten, file.readBytes())
        assertEquals(1, quarantined().size)
    }

    /** As [undoneAndClosedOnRemoving], of a photo. */
    private fun photoUndoneAndClosedOnRemoving(file: File) {
        val done = withTarget(file) { writer.replace(it, throughDcim, file.name) { editedCopy() } }
        store.reopen(done.entry)
        withTarget(file) { writer.restore(it, done.entry) }
        assertArrayEquals(original, file.readBytes())
        madeByTheVersionBefore()
        assertTrue(done.entry.data.delete())
    }

    @Test
    fun `a photo with a position that was undone is not put where the gallery shows it`() {
        // The rewritten photo is the one with the position. It is kept, and nobody gets to see it.
        val file = photo()
        photoUndoneAndClosedOnRemoving(file)

        val restored = keeping.restoreUnfinished { open(file) }.single()

        assertEquals(SafeWriter.Restored.Outcome.DAMAGED, restored.outcome)
        assertNull(restored.kept)
        assertNull(restored.rewritten)
        assertEquals(" What the app had saved of the file is kept in its own storage.", restored.note)
        assertEquals("set aside for the gallery", emptyList<String>(), recovered.list()!!.toList())
        assertArrayEquals(edited, theResult().readBytes())
        assertArrayEquals(original, file.readBytes())
        assertEquals(1, quarantined().size)
        assertTrue("it is reported once", keeping.restoreUnfinished { open(file) }.isEmpty())
    }

    @Test
    fun `nor when the photo itself was deleted since`() {
        val file = photo()
        photoUndoneAndClosedOnRemoving(file)
        val toldGone = SafeWriter(store, setAside = { name, copy -> File(recovered, name).also { copy.copyTo(it) } }, isGone = { true })

        val restored = toldGone.restoreUnfinished { throw FileNotFoundException("No such file") }.single()

        assertEquals(SafeWriter.Restored.Outcome.GONE, restored.outcome)
        assertEquals(emptyList<String>(), recovered.list()!!.toList())
        assertEquals(1, quarantined().size)
    }

    @Test
    fun `a half-written photo that lost its copy and the seal leaves what was being written`() {
        val file = photo()
        leftUnfinished(file, throughDcim)
        val halfWritten = file.readBytes()
        assertTrue(theCopy().delete() && File(backups, backups.list()!!.single { it.endsWith(".seal") }).delete())
        store.sweep()

        val restored = keeping.restoreUnfinished { open(file) }.single()

        assertEquals(SafeWriter.Restored.Outcome.DAMAGED, restored.outcome)
        assertArrayEquals(edited, restored.rewritten!!.readBytes())
        assertTrue(restored.note, restored.note.startsWith(" The copy of the original is gone. What is left of the file as the write was to leave it was kept as "))
        assertArrayEquals(halfWritten, file.readBytes())
        assertEquals("it is settled", emptyList<String>(), backups.list()!!.toList())
    }

    @Test
    fun `and stays out of the gallery when it may have been undone`() {
        val file = photo()
        photoUndoneAndClosedOnRemoving(file)
        assertTrue(File(backups, backups.list()!!.single { it.endsWith(".seal") }).delete())

        assertEquals(SafeWriter.Restored.Outcome.DAMAGED, keeping.restoreUnfinished { open(file) }.single().outcome)
        store.sweep()

        assertEquals(emptyList<String>(), recovered.list()!!.toList())
        assertArrayEquals(edited, theResult().readBytes())
        assertArrayEquals(original, file.readBytes())
        assertEquals(1, quarantined().size)
    }

    @Test
    fun `a photo of the version before is still set aside from a copy that is there`() {
        val file = photo()
        leftUnfinished(file, throughDcim)
        madeByTheVersionBefore()
        theCopy().writeBytes(byteArrayOf(4, 5, 6))

        val restored = keeping.restoreUnfinished { open(file) }.single()

        assertEquals(SafeWriter.Restored.Outcome.DAMAGED, restored.outcome)
        assertArrayEquals(byteArrayOf(4, 5, 6), restored.kept!!.readBytes())
        assertArrayEquals(edited, restored.rewritten!!.readBytes())
    }

    @Test
    fun `nor does it come back before the next write to the video`() {
        val file = photo()
        undoneAndClosedOnRemoving(file)

        val error = failure { withTarget(file) { writer.finishUnfinished(it, throughCamera) } }

        assertTrue(error.message, error.message!!.contains("What the app had saved of the file is kept in its own storage."))
        assertArrayEquals(original, file.readBytes())
        withTarget(file) { writer.finishUnfinished(it, throughCamera) }
        assertArrayEquals(original, file.readBytes())
    }

    @Test
    fun `a video the version before left half-written is still put right from a copy that is there`() {
        // Only a copy that is missing says nothing. One that is there, whole or damaged, is that of an unfinished write.
        val file = photo()
        patchLeftUnfinished(file)
        madeByTheVersionBefore()
        assertEquals(SafeWriter.Restored.Outcome.PUT_BACK, keeping.restoreUnfinished { open(file) }.single().outcome)
        assertArrayEquals(original, file.readBytes())

        patchLeftUnfinished(file)
        madeByTheVersionBefore()
        theCopy().writeBytes(byteArrayOf(4, 5, 6))
        assertEquals(SafeWriter.Restored.Outcome.COMPLETED, keeping.restoreUnfinished { open(file) }.single().outcome)
        assertTrue(withTarget(file, patch::isAppliedTo))
    }

    @Test
    fun `with the copy gone another video in its place is left alone, and what is left is kept`() {
        val file = photo()
        patchLeftUnfinished(file)
        assertTrue(theCopy().delete())
        file.writeBytes(another)

        val restored = keeping.restoreUnfinished { open(file) }.single()

        assertEquals(SafeWriter.Restored.Outcome.REPLACED, restored.outcome)
        assertArrayEquals(another, file.readBytes())
        assertEquals(" What the app had saved of the file is kept in its own storage.", restored.note)
        assertEquals(1, quarantined().size)
        store.sweep()
        assertEquals(listOf("held", "meta", "new", "seal"), backups.list()!!.map { it.substringAfter('.') }.sorted())
    }

    @Test
    fun `with what was being written damaged a video is put back from the copy alone`() {
        val file = photo()
        patchLeftUnfinished(file)
        theResult().writeBytes(byteArrayOf(1, 2, 3))

        // The strict restore, as an undo or a roll back does it, wants both whole.
        assertTrue(failure { withTarget(file) { writer.restore(it, store.interrupted().single()) } } is DamagedBackupException)
        val restored = keeping.restoreUnfinished { open(file) }.single()

        assertEquals(SafeWriter.Restored.Outcome.PUT_BACK, restored.outcome)
        assertArrayEquals(original, file.readBytes())
        assertEquals(emptyList<String>(), backups.list()!!.toList())
    }

    @Test
    fun `with one of the two damaged another video in its place is still left alone`() {
        // What is left is enough to make the video whole – but only the video it was saved from.
        for (damageTheCopy in listOf(true, false)) {
            backups.deleteRecursively()
            val file = temp.newFile().also { it.writeBytes(original) }
            patchLeftUnfinished(file)
            (if (damageTheCopy) theCopy() else theResult()).writeBytes(byteArrayOf(1, 2, 3))
            val other = ByteArray(700_010) { (it * 5 % 241).toByte() }
            file.writeBytes(other)

            val restored = keeping.restoreUnfinished { open(file) }.single()

            assertEquals(SafeWriter.Restored.Outcome.REPLACED, restored.outcome)
            assertArrayEquals(other, file.readBytes())
            assertEquals(1, quarantined().size)
        }
    }

    @Test
    fun `a video is not touched when neither of the two is whole, and both stay`() {
        val file = photo()
        patchLeftUnfinished(file)
        val halfWritten = file.readBytes()
        theCopy().writeBytes(byteArrayOf(4, 5, 6))
        theResult().writeBytes(byteArrayOf(1, 2, 3))

        val restored = keeping.restoreUnfinished { open(file) }.single()

        assertEquals(SafeWriter.Restored.Outcome.DAMAGED, restored.outcome)
        assertArrayEquals(halfWritten, file.readBytes())
        assertEquals(1, quarantined().size)
        assertArrayEquals(byteArrayOf(4, 5, 6), theCopy().readBytes())
        assertArrayEquals(byteArrayOf(1, 2, 3), theResult().readBytes())
    }

    @Test
    fun `a video whose seal is gone is not touched either`() {
        // With the seal went the sample that tells this video from another.
        val file = photo()
        patchLeftUnfinished(file)
        val halfWritten = file.readBytes()
        val seal = File(backups, theCopy().name.replace(".data", ".seal"))
        val good = seal.readText()

        for (broken in listOf(null, good.lines().filterNot { it.startsWith("identity.sha256") }.joinToString("\n"), good.replace(Regex("identity\\.length=\\d+"), "identity.length=x"))) {
            if (broken == null) assertTrue(seal.delete()) else seal.writeText(broken)
            val error = failure { withTarget(file) { writer.restore(it, store.interrupted().single()) } }
            assertTrue("seal: $broken", error is DamagedBackupException)
            assertArrayEquals(halfWritten, file.readBytes())
        }

        assertEquals(SafeWriter.Restored.Outcome.DAMAGED, keeping.restoreUnfinished { open(file) }.single().outcome)
        assertArrayEquals(halfWritten, file.readBytes())
        assertEquals(1, quarantined().size)
    }

    @Test
    fun `before the next write a video that was given up is said to be, and then stands in nobody's way`() {
        val file = photo()
        patchLeftUnfinished(file)
        file.writeBytes(another)

        val error = failure { withTarget(file) { writer.finishUnfinished(it, throughCamera) } }
        assertEquals(
            "An earlier write of a position to this file was never finished, and the file has been replaced with another one since." +
                " What the app had saved of the file is kept in its own storage. Nothing was written this time; check the file and try again",
            error.message,
        )

        withTarget(file) { writer.finishUnfinished(it, throughCamera) }
        assertArrayEquals(another, file.readBytes())
        assertEquals(1, quarantined().size)
    }

    @Test
    fun `before the next write a video that can only be completed is completed, and the write goes ahead`() {
        val file = photo()
        patchLeftUnfinished(file)
        val saved = theCopy().readBytes()
        theCopy().writeBytes(saved.copyOf(saved.size - 1))

        withTarget(file) { writer.finishUnfinished(it, throughCamera) }

        assertTrue(withTarget(file, patch::isAppliedTo))
        assertEquals(emptyList<String>(), backups.list()!!.toList())
    }

    @Test
    fun `an undo of a video that was changed elsewhere since, cut short, is finished on the next start`() {
        // Something else in the file was changed in between: outside what the write changed, so
        // the undo leaves it. The video is from then on the one the undo was started on, change and all.
        val file = photo()
        val done = withTarget(file) { writer.patch(it, throughDcim, file.name, plan = { patch }) }
        changeByte(file, 300_000)

        val error = failure { withTarget(file) { writer.undo(Flaky(it, budget = 20, heals = false), done) } }
        assertTrue(error.message, error.message!!.contains("restores it the next time it starts"))
        assertFalse(withTarget(file, patch::isAppliedTo))

        val afterRestart = BackupStore(backups)
        assertEquals(SafeWriter.Restored.Outcome.PUT_BACK, SafeWriter(afterRestart).restoreUnfinished { open(file) }.single().outcome)

        assertArrayEquals(original.copyOf().also { it[300_000] = (it[300_000].toInt() xor 0x01).toByte() }, file.readBytes())
        assertEquals(emptyList<String>(), backups.list()!!.toList())
    }

    // ---- a file that was deleted ----------------------------------------------------------------

    /** What the provider says when it is asked whether a file is gone. */
    private var deleted = true
    private val asked = ArrayList<String>()

    /** As [keeping], and able to ask the provider whether a file that will not open is gone. */
    private val told by lazy {
        SafeWriter(
            store,
            setAside = { name, copy -> File(recovered, name).also { copy.copyTo(it) } },
            isGone = { uri ->
                asked += uri
                deleted
            },
        )
    }

    private fun cannotOpen(): RandomAccessTarget = throw FileNotFoundException("No such file")

    @Test
    fun `the copy of a photo that was deleted since is set aside and the write given up`() {
        val file = photo()
        leftUnfinished(file, throughDcim)
        file.delete()

        val restored = told.restoreUnfinished { cannotOpen() }.single()

        assertEquals(SafeWriter.Restored.Outcome.GONE, restored.outcome)
        val kept = restored.kept!!
        assertEquals(File(recovered, "IMG_1.jpg"), kept)
        assertArrayEquals("the original is kept for the user", original, kept.readBytes())
        assertEquals(" The copy of the original was kept as ${kept.path}.", restored.note)
        assertEquals(null, restored.rewritten)
        assertEquals(listOf(throughDcim), asked)
        // Nothing waits for a file that will not come back, and nothing is said again at the next start.
        assertEquals(emptyList<String>(), backups.list()!!.toList())
        assertTrue(told.restoreUnfinished { cannotOpen() }.isEmpty())
    }

    @Test
    fun `a photo that merely cannot be opened keeps its copy for the next start`() {
        val file = photo()
        leftUnfinished(file, throughDcim)
        deleted = false

        val restored = told.restoreUnfinished { cannotOpen() }.single()

        assertEquals(SafeWriter.Restored.Outcome.FAILED, restored.outcome)
        assertTrue(restored.failure is FileNotFoundException)
        assertArrayEquals(original, theCopy().readBytes())
        assertTrue(recovered.list()!!.isEmpty())
        // The card is back in: the photo is put right after all.
        assertEquals(SafeWriter.Restored.Outcome.PUT_BACK, told.restoreUnfinished { open(file) }.single().outcome)
        assertArrayEquals(original, file.readBytes())
    }

    @Test
    fun `a provider that cannot tell whether the file is gone has not said that it is`() {
        val file = photo()
        leftUnfinished(file, throughDcim)
        val unsure = SafeWriter(
            store,
            setAside = { name, copy -> File(recovered, name).also { copy.copyTo(it) } },
            isGone = { throw SecurityException("no access to the folder any more") },
        )

        val restored = unsure.restoreUnfinished { cannotOpen() }.single()

        assertEquals(SafeWriter.Restored.Outcome.FAILED, restored.outcome)
        assertArrayEquals(original, theCopy().readBytes())
        assertTrue(recovered.list()!!.isEmpty())
    }

    @Test
    fun `whether the file is gone is asked only when it would not open`() {
        val file = photo()
        // It opens and is put back: nobody is asked.
        leftUnfinished(file, throughDcim)
        assertEquals(SafeWriter.Restored.Outcome.PUT_BACK, told.restoreUnfinished { open(file) }.single().outcome)
        // Another file is in its place: that is what is said, whatever the provider makes of the address.
        leftUnfinished(file, throughDcim)
        file.writeBytes(another)
        assertEquals(SafeWriter.Restored.Outcome.REPLACED, told.restoreUnfinished { open(file) }.single().outcome)

        assertTrue(asked.isEmpty())
    }

    @Test
    fun `the copy of a deleted photo stays in the store while there is nowhere to put it`() {
        val file = photo()
        leftUnfinished(file, throughDcim)
        file.delete()
        val nowhere = SafeWriter(store, isGone = { true })

        val today = nowhere.restoreUnfinished { cannotOpen() }.single()
        assertEquals(SafeWriter.Restored.Outcome.FAILED, today.outcome)
        assertTrue(today.failure is FileNotFoundException)
        assertArrayEquals(original, theCopy().readBytes())

        assertEquals(SafeWriter.Restored.Outcome.GONE, told.restoreUnfinished { cannotOpen() }.single().outcome)
        assertArrayEquals(original, File(recovered, "IMG_1.jpg").readBytes())
    }

    @Test
    fun `what is kept of a deleted video is dropped, for it puts nothing right any more`() {
        val file = photo()
        patchLeftUnfinished(file)
        file.delete()

        val restored = told.restoreUnfinished { cannotOpen() }.single()

        assertEquals(SafeWriter.Restored.Outcome.GONE, restored.outcome)
        assertEquals(null, restored.kept)
        assertEquals("", restored.note)
        assertTrue(recovered.list()!!.isEmpty())
        assertEquals(emptyList<String>(), backups.list()!!.toList())
        assertFalse(told.hasUnfinished(throughDcim))
    }

    @Test
    fun `a deleted video that merely cannot be opened keeps what was saved of it`() {
        val file = photo()
        patchLeftUnfinished(file)
        val saved = theCopy().readBytes()
        deleted = false

        assertEquals(SafeWriter.Restored.Outcome.FAILED, told.restoreUnfinished { cannotOpen() }.single().outcome)

        assertArrayEquals(saved, theCopy().readBytes())
        assertTrue(quarantined().isEmpty())
        assertTrue(told.hasUnfinished(throughDcim))
    }

    @Test
    fun `an undo that was cut short on a file deleted since can never be finished`() {
        val file = photo()
        val done = withTarget(file) { told.replace(it, throughDcim, file.name) { editedCopy() } }
        failure { withTarget(file) { told.undo(Flaky(it, budget = 300_000, heals = false), done) } }
        file.delete()

        assertEquals(SafeWriter.Restored.Outcome.GONE, told.restoreUnfinished { cannotOpen() }.single().outcome)

        assertEquals(SafeWriter.UndoOutcome.GIVEN_UP, writer.undoOutcome(done))
        assertTrue(lost { writer.undoFinished(done) }.message!!.contains("deleted"))
    }

    // ---- an undo that cannot be had --------------------------------------------------------------

    @Test
    fun `only an undo that failed in passing is offered again`() {
        assertTrue(undoStillPossibleAfter(IOException("storage failed")))
        assertTrue(undoStillPossibleAfter(FileNotFoundException("the card is out")))
        assertFalse(undoStillPossibleAfter(FileChangedException("IMG_1.jpg")))
        assertFalse(undoStillPossibleAfter(UndoLostException("the safety copy is gone")))
        assertFalse(undoStillPossibleAfter(DamagedBackupException("IMG_1.jpg")))
    }

    @Test
    fun `an undo with a damaged copy is refused and the write stays a finished one`() {
        val file = photo()
        val done = withTarget(file) { writer.replace(it, "uri", file.name) { editedCopy() } }
        done.entry.data.writeBytes(original.copyOf(699_000))

        val error = failure { withTarget(file) { writer.undo(it, done) } }

        assertTrue(error is DamagedBackupException)
        assertFalse("no later attempt finds the copy whole again", undoStillPossibleAfter(error))
        assertArrayEquals(edited, file.readBytes())
        // Had it been made to count as unfinished first, the next start would report a file that
        // "could not be put back" – and this one holds a write that went through.
        assertTrue(store.interrupted().isEmpty())
    }

    @Test
    fun `a copy made by an earlier version of the app is put back as it was then`() {
        // No seal and nothing kept beside the copy: there is nothing to hold the copy or the file against.
        // Its record says nothing of a format, which is how it is told from a new one that lost its seal.
        val file = photo()
        backups.mkdirs()
        File(backups, "0000000000001-earlier.meta").writeText("#Sat Dec 19 10:00:00 CET 2026\ntarget=uri\nname=${file.name}\nkind=WHOLE_FILE\n")
        File(backups, "0000000000001-earlier.data").writeBytes(original)
        file.writeBytes(byteArrayOf(1, 2, 3))
        assertTrue(store.interrupted().single().isLegacy)

        assertEquals(SafeWriter.Restored.Outcome.PUT_BACK, writer.restoreUnfinished { open(file) }.single().outcome)

        assertArrayEquals(original, file.readBytes())
    }
}
