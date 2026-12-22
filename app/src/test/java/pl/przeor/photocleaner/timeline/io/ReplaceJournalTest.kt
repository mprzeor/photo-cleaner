package pl.przeor.photocleaner.timeline.io

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import pl.przeor.photocleaner.di.DocumentKey
import pl.przeor.photocleaner.timeline.io.ReplaceJournal.Recovered.State
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream

class ReplaceJournalTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val uri = "content://docs/photo.jpg"
    private val old = "old photo bytes, quite a few of them".toByteArray()
    private val new = "the rewritten photo with its new date".toByteArray()

    /**
     * Documents held in memory, each under what it is (a provider serves one file under every
     * address that leads to it); a failing write leaves the document truncated, as a killed copy would.
     */
    private class FakeSink(val docs: MutableMap<String, ByteArray>) : ReplaceJournal.Sink {
        var failures = 0
        var corruptSilently = false
        var writes = 0

        /** The storage the documents are on is not there – an SD card that is out. Nothing opens, and nothing is known to be gone. */
        var away = false

        /** The storage goes away once this many writes have gone through, as when the app is killed between two of them. */
        var goesAwayAfter = Int.MAX_VALUE

        /** What a failing write leaves in the document instead of the beginning of the new content: another app got in between. */
        var leftByAFailure: ByteArray? = null

        /** The addresses the writes came through. */
        val targets = ArrayList<String>()

        /** What was done to the documents, in order; a test adds what else it wants to see among it. */
        val events = ArrayList<String>()

        /** Runs when a document is read, before it is. */
        var beforeRead: () -> Unit = {}

        override fun write(target: String, source: File) {
            if (writes >= goesAwayAfter) away = true
            val document = DocumentKey.of(target)
            if (away || document !in docs) throw FileNotFoundException("no such document")
            events += "write"
            writes++
            targets += target
            if (failures > 0) {
                failures--
                docs[document] = leftByAFailure ?: source.readBytes().copyOf(5)
                throw IOException("storage went away")
            }
            docs[document] = if (corruptSilently) source.readBytes().copyOf(5) else source.readBytes()
        }

        override fun matches(target: String, expected: File): Boolean = docs[DocumentKey.of(target)]?.contentEquals(expected.readBytes()) == true

        override fun <T> read(target: String, read: (InputStream) -> T): T {
            events += "read"
            beforeRead()
            val bytes = docs[DocumentKey.of(target)]?.takeUnless { away } ?: throw FileNotFoundException("no such document")
            return read(bytes.inputStream())
        }

        override fun isGone(target: String): Boolean = !away && DocumentKey.of(target) !in docs
    }

    /** A save the way the app makes it: it says what the document held when the new content was made from it. */
    private fun ReplaceJournal.save(target: String, content: File) =
        commit(target, "photo.jpg", content, replaces = ContentDigest.of(docs.getValue(DocumentKey.of(target)).inputStream()))

    // One photo, addressed through two folders the user picked: DCIM, and DCIM/Camera inside it.
    private val storage = "content://com.android.externalstorage.documents"
    private val throughDcim = "$storage/tree/primary%3ADCIM/document/primary%3ADCIM%2FCamera%2FIMG_1.jpg"
    private val throughCamera = "$storage/tree/primary%3ADCIM%2FCamera/document/primary%3ADCIM%2FCamera%2FIMG_1.jpg"
    private val camera = DocumentKey.of(throughDcim)

    private val docs = HashMap<String, ByteArray>().apply { put("content://docs/photo.jpg", "old photo bytes, quite a few of them".toByteArray()) }
    private val dir: File by lazy { File(temp.root, "pending-writes") }

    private fun journal(sink: FakeSink, rescue: (String, File) -> File? = { _, _ -> null }) = ReplaceJournal(dir, sink, rescue)

    private fun work(journal: ReplaceJournal): File = journal.newWorkFile().also { it.writeBytes(new) }

    private fun leftovers(): List<String> = dir.listFiles().orEmpty().map { it.name.substringAfter('.') }.sorted()

    @Test
    fun contentFromOutsideTheWorkFolderIsAcceptedAndConsumed() {
        // Undo hands back the kept copy of the original, which lives in another folder.
        val journal = journal(FakeSink(docs))
        journal.save(uri, work(journal))
        val original = temp.newFile("1.orig").also { it.writeBytes(old) }

        journal.save(uri, original)

        assertArrayEquals(old, docs[uri])
        assertFalse(original.exists())
        assertTrue(leftovers().isEmpty())
    }

    @Test
    fun digestTellsEqualContentFromChangedContent() {
        val a = temp.newFile("a").also { it.writeBytes(new) }
        val b = temp.newFile("b").also { it.writeBytes(new) }
        val c = temp.newFile("c").also { it.writeBytes(new.copyOf().also { bytes -> bytes[3]++ }) }
        assertArrayEquals(ContentDigest.of(a), ContentDigest.of(b))
        assertArrayEquals(ContentDigest.of(a), ContentDigest.of(new.inputStream()))
        assertFalse(ContentDigest.of(a).contentEquals(ContentDigest.of(c)))
        assertEquals(32, ContentDigest.of(a).size)
    }

    @Test
    fun commitReplacesTheDocumentAndLeavesNothingBehind() {
        val sink = FakeSink(docs)
        val journal = journal(sink)
        journal.save(uri, work(journal))
        assertArrayEquals(new, docs[uri])
        assertTrue(leftovers().isEmpty())
        assertTrue(journal.recover().isEmpty())
    }

    @Test
    fun aFailedWriteIsRetriedOnce() {
        val sink = FakeSink(docs).apply { failures = 1 }
        val journal = journal(sink)
        journal.save(uri, work(journal))
        assertEquals(2, sink.writes)
        assertArrayEquals(new, docs[uri])
        assertTrue(leftovers().isEmpty())
    }

    @Test
    fun anInterruptedWriteIsFinishedOnTheNextStart() {
        val dying = FakeSink(docs).apply { failures = 2 }
        val journal = journal(dying)
        try {
            journal.save(uri, work(journal))
            fail("the commit should have reported the interruption")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("completed when the app starts again"))
        }
        // The document is damaged, but the finished copy and its journal entry are still there.
        assertEquals(5, docs[uri]!!.size)
        assertEquals(listOf("data", "journal"), leftovers())

        val recovered = journal(FakeSink(docs)).recover() // "the next start"
        assertEquals(listOf(ReplaceJournal.Recovered("photo.jpg", State.FINISHED)), recovered)
        assertArrayEquals(new, docs[uri])
        assertTrue(leftovers().isEmpty())
    }

    @Test
    fun aWriteThatDoesNotReadBackIsNotTakenForDone() {
        val journal = journal(FakeSink(docs).apply { corruptSilently = true })
        try {
            journal.save(uri, work(journal))
            fail("content that differs after writing must not pass")
        } catch (e: IOException) {
            assertEquals(listOf("data", "journal"), leftovers())
        }
        assertEquals(State.FINISHED, journal(FakeSink(docs)).recover().single().state)
        assertArrayEquals(new, docs[uri])
    }

    @Test
    fun recoveryThatFailsAgainKeepsTheCopyForLater() {
        val journal = journal(FakeSink(docs).apply { failures = 2 })
        assertTrue(runCatching { journal.save(uri, work(journal)) }.isFailure)

        val stillBroken = journal(FakeSink(docs).apply { failures = 1 }).recover()
        assertEquals(State.PENDING, stillBroken.single().state)
        assertEquals(listOf("data", "journal"), leftovers())

        assertEquals(State.FINISHED, journal(FakeSink(docs)).recover().single().state)
        assertArrayEquals(new, docs[uri])
        assertTrue(leftovers().isEmpty())
    }

    @Test
    fun leftoversOfAWriteThatNeverBeganAreRemovedAndTheDocumentStaysAsItWas() {
        dir.mkdirs()
        File(dir, "1111.work").writeBytes(new)          // killed while preparing the copy
        File(dir, "2222.data").writeBytes(new)          // killed just before the journal entry
        File(dir, "3333.journal.tmp").writeText("1\n")  // killed while writing the entry
        File(dir, "4444.journal").writeText("1\n$uri\n${new.size}\nphoto.jpg") // entry without its data
        val sink = FakeSink(docs)
        assertTrue(journal(sink).recover().isEmpty())
        assertEquals(0, sink.writes)
        assertArrayEquals(old, docs[uri])
        assertTrue(leftovers().isEmpty())
    }

    @Test
    fun aWorkFileOfThisProcessIsNotMistakenForALeftover() {
        val journal = journal(FakeSink(docs))
        val inProgress = work(journal)
        assertTrue(journal.recover().isEmpty())
        assertTrue(inProgress.isFile)
        journal.save(uri, inProgress)
        assertArrayEquals(new, docs[uri])
    }

    @Test
    fun whenTheDocumentIsGoneTheCopyIsRescuedOrKept() {
        val journal = journal(FakeSink(docs).apply { failures = 2 })
        assertTrue(runCatching { journal.save(uri, work(journal)) }.isFailure)
        docs.remove(uri) // the user deleted the damaged file

        val kept = journal(FakeSink(docs)).recover()
        assertEquals(State.PENDING, kept.single().state)
        assertEquals(listOf("data", "journal"), leftovers())

        val rescueDir = temp.newFolder("recovered")
        val rescued = journal(FakeSink(docs)) { name, data -> File(rescueDir, name).also { data.copyTo(it) } }.recover()
        assertEquals(State.RESCUED, rescued.single().state)
        assertEquals(File(rescueDir, "photo.jpg").path, rescued.single().detail)
        assertArrayEquals(new, File(rescueDir, "photo.jpg").readBytes())
        assertTrue(leftovers().isEmpty())
        assertFalse(uri in docs)
    }

    // ---- an entry that was damaged after it was written ---------------------------------------

    /** An unfinished save of [new] to the document, which it left cut short; returns its journal file. */
    private fun unfinishedSave(): File {
        failTwice(new)
        assertEquals(5, docs[uri]!!.size)
        return dir.listFiles().orEmpty().single { it.name.endsWith(".journal") }
    }

    private fun rescueInto(folder: File): (String, File) -> File? = { name, data -> File(folder, name).also { data.copyTo(it) } }

    @Test
    fun theCopyOfAnEntryThatCannotBeReadIsHandedOverAndNotDeleted() {
        // The document was cut short by the interrupted write, so the copy is the only whole one.
        val entry = unfinishedSave()
        entry.writeText("garbage")
        val id = entry.name.removeSuffix(".journal")
        val rescueDir = temp.newFolder("recovered")
        val sink = FakeSink(docs)

        val recovered = journal(sink, rescueInto(rescueDir)).recover().single()

        assertEquals(State.SALVAGED, recovered.state)
        assertEquals("unfinished-save-${id.take(8)}", recovered.name)
        assertEquals(File(rescueDir, recovered.name).path, recovered.detail)
        assertArrayEquals(new, File(rescueDir, recovered.name).readBytes())
        assertEquals("nothing may be written on the word of a damaged entry", 0, sink.writes)
        assertTrue(leftovers().isEmpty())
    }

    @Test
    fun theCopyOfADamagedEntryIsKeptUntilItCanBeHandedOver() {
        val entry = unfinishedSave()
        entry.writeText("garbage")
        val data = File(dir, entry.name.removeSuffix(".journal") + ".data")

        // Nowhere to put it today (no shared storage, say): it must still be there tomorrow.
        val today = journal(FakeSink(docs)).recover().single()
        assertEquals(State.PENDING, today.state)
        assertEquals(listOf("data", "journal"), leftovers())
        assertArrayEquals(new, data.readBytes())

        val rescueDir = temp.newFolder("recovered")
        val tomorrow = journal(FakeSink(docs), rescueInto(rescueDir)).recover().single()
        assertEquals(State.SALVAGED, tomorrow.state)
        assertArrayEquals(new, File(tomorrow.detail!!).readBytes())
        assertTrue(leftovers().isEmpty())
    }

    @Test
    fun aCopyThatNoLongerHasTheRecordedLengthIsNotWrittenToTheDocument() {
        val entry = unfinishedSave()
        val data = File(dir, entry.name.removeSuffix(".journal") + ".data")
        data.writeBytes(new.copyOf(new.size - 3)) // the copy itself was damaged
        val rescueDir = temp.newFolder("recovered")
        val sink = FakeSink(docs)

        val recovered = journal(sink, rescueInto(rescueDir)).recover().single()

        assertEquals(State.SALVAGED, recovered.state)
        assertEquals("photo.jpg", recovered.name) // the entry is readable, so the name is known
        assertEquals(0, sink.writes)
        assertEquals(new.size - 3, File(rescueDir, "photo.jpg").length().toInt())
        assertTrue(leftovers().isEmpty())
    }

    @Test
    fun aDamagedEntryIsNotAppliedBeforeTheNextWriteEither() {
        val entry = unfinishedSave()
        entry.writeText("garbage")
        val sink = FakeSink(docs)

        journal(sink).finish(uri)

        assertEquals(0, sink.writes)
        assertEquals(listOf("data", "journal"), leftovers())
    }

    @Test
    fun anEntryThatDamageMadePointElsewhereIsNotFollowed() {
        // One changed character in the address, and the entry names another photo that exists.
        val other = "content://docs/other.jpg"
        docs[other] = old
        val entry = unfinishedSave()
        val lines = entry.readText().split('\n')
        entry.writeText((listOf(lines[0], other) + lines.drop(2)).joinToString("\n"))
        val rescueDir = temp.newFolder("recovered")
        val sink = FakeSink(docs)

        val recovered = journal(sink, rescueInto(rescueDir)).recover().single()

        assertEquals(State.SALVAGED, recovered.state)
        assertEquals(0, sink.writes)
        assertArrayEquals(old, docs[other])
        assertArrayEquals(new, File(recovered.detail!!).readBytes())
    }

    @Test
    fun contentThatWasDamagedWithoutChangingItsLengthIsNotWritten() {
        val entry = unfinishedSave()
        val data = File(dir, entry.name.removeSuffix(".journal") + ".data")
        val damaged = new.copyOf().also { it[7] = (it[7] + 1).toByte() }
        data.writeBytes(damaged)
        val sink = FakeSink(docs)

        // Not before the next write to the document ...
        journal(sink).finish(uri)
        assertEquals(0, sink.writes)
        assertEquals(listOf("data", "journal"), leftovers())

        // ... and not at the next start, where what is left of it is handed over.
        val rescueDir = temp.newFolder("recovered")
        val recovered = journal(sink, rescueInto(rescueDir)).recover().single()
        assertEquals(State.SALVAGED, recovered.state)
        assertEquals(0, sink.writes)
        assertArrayEquals(damaged, File(rescueDir, "photo.jpg").readBytes())
        assertTrue(leftovers().isEmpty())
    }

    @Test
    fun anEntryOfAnEarlierVersionOfTheAppIsStillCompleted() {
        dir.mkdirs()
        File(dir, "5555.data").writeBytes(new)
        File(dir, "5555.journal").writeText("1\n$uri\n${new.size}\nphoto.jpg")

        assertEquals(listOf(ReplaceJournal.Recovered("photo.jpg", State.FINISHED)), journal(FakeSink(docs)).recover())

        assertArrayEquals(new, docs[uri])
        assertTrue(leftovers().isEmpty())
    }

    @Test
    fun aDamagedEntryDoesNotPassForOneOfAnEarlierVersion() {
        // Those had no checksum. A newer entry must not get around its own by a damaged first line.
        val entry = unfinishedSave()
        entry.writeText("1" + entry.readText().drop(1))
        val sink = FakeSink(docs)

        assertEquals(State.PENDING, journal(sink).recover().single().state)
        assertEquals(0, sink.writes)
    }

    // ---- an entry that does not read today ------------------------------------------------------

    /** Makes [entry] fail to read, as a storage error does, without damaging it; returns what makes it readable again. */
    private fun unreadable(entry: File): () -> Unit {
        val text = entry.readText()
        val modified = entry.lastModified()
        assertTrue(entry.delete() && entry.mkdir() && entry.setLastModified(modified)) // as old as it was: the order of the entries is by age
        return {
            assertTrue(entry.delete())
            entry.writeText(text)
            assertTrue(entry.setLastModified(modified))
        }
    }

    @Test
    fun anEntryThatDoesNotReadTodayIsKeptWithItsContent() {
        val entry = unfinishedSave()
        val id = entry.name.removeSuffix(".journal")
        val readableAgain = unreadable(entry)
        val rescueDir = temp.newFolder("recovered")
        val sink = FakeSink(docs)

        // Not damaged, as far as anybody can tell: the content stays where the next start finds it.
        val today = journal(sink, rescueInto(rescueDir)).recover()
        assertEquals(listOf(ReplaceJournal.Recovered("unfinished-save-${id.take(8)}", State.PENDING, "its record cannot be read right now")), today)
        assertEquals(0, sink.writes)
        assertTrue(rescueDir.list()!!.isEmpty())
        assertEquals(listOf("data", "journal"), leftovers())

        readableAgain()
        assertEquals(listOf(ReplaceJournal.Recovered("photo.jpg", State.FINISHED)), journal(sink, rescueInto(rescueDir)).recover())
        assertArrayEquals(new, docs[uri])
        assertTrue(leftovers().isEmpty())
    }

    @Test
    fun nothingIsWrittenToAnyDocumentWhileAnEntryDoesNotRead() {
        // Nobody can tell which document that entry is about, so it may be this one.
        val readableAgain = unreadable(unfinishedSave())
        val sink = FakeSink(docs)

        for (target in listOf(uri, "content://docs/other.jpg")) {
            try {
                journal(sink).finish(target)
                fail("a write to $target was let through")
            } catch (e: IOException) {
                assertTrue(e.message, e.message!!.startsWith("The record of an earlier unfinished save cannot be read right now"))
            }
        }
        assertEquals(0, sink.writes)

        readableAgain()
        journal(sink).finish(uri)
        assertArrayEquals(new, docs[uri])
    }

    @Test
    fun laterSavesWaitWhileAnEarlierEntryDoesNotRead() {
        // The later one may be of the same document, and must then not be completed first.
        val other = "content://docs/other.jpg"
        docs[other] = old
        failTwice(new)
        failTwice("the other photo, rewritten".toByteArray(), target = other)
        age(new, 1_000_000L)
        age("the other photo, rewritten".toByteArray(), 2_000_000L)
        val earlier = dir.listFiles().orEmpty().single { it.name.endsWith(".journal") && it.lastModified() == 1_000_000L }
        val readableAgain = unreadable(earlier)
        val sink = FakeSink(docs)

        val today = journal(sink).recover()
        assertEquals(listOf(State.PENDING, State.PENDING), today.map { it.state })
        assertEquals("the record of an earlier save cannot be read right now", today[1].detail)
        assertEquals(0, sink.writes)
        assertEquals(listOf("data", "data", "journal", "journal"), leftovers())

        readableAgain()
        assertEquals(listOf(State.FINISHED, State.FINISHED), journal(sink).recover().map { it.state })
        assertTrue(leftovers().isEmpty())
    }

    // ---- a document that cannot be reached, and one that is no longer the same -------------------

    @Test
    fun aDocumentThatDoesNotOpenIsNotTakenForGone() {
        // With the SD card out the provider says "no such document" as well. The copy must not be
        // moved away over that: the photo is still cut short when the card is back.
        unfinishedSave()
        val rescueDir = temp.newFolder("recovered")
        val sink = FakeSink(docs).apply { away = true }

        val cardOut = journal(sink, rescueInto(rescueDir)).recover()
        assertEquals(listOf(ReplaceJournal.Recovered("photo.jpg", State.PENDING, "no such document")), cardOut)
        assertTrue(rescueDir.list()!!.isEmpty())
        assertEquals(listOf("data", "journal"), leftovers())

        sink.away = false
        assertEquals(State.FINISHED, journal(sink, rescueInto(rescueDir)).recover().single().state)
        assertArrayEquals(new, docs[uri])
    }

    @Test
    fun aSaveIsCompletedOverWhatItFoundAndOverAnyPartOfItsOwnContent() {
        // Wherever the write stopped: before its first byte, in the middle, after the last.
        for (left in listOf(old, ByteArray(0), new.copyOf(1), new.copyOf(new.size - 1), new)) {
            dir.deleteRecursively()
            docs[uri] = old
            failTwice(new)
            docs[uri] = left

            assertEquals(State.FINISHED, journal(FakeSink(docs)).recover().single().state)

            assertArrayEquals(new, docs[uri])
            assertTrue(leftovers().isEmpty())
        }
    }

    @Test
    fun aSaveIsNotCompletedOverAFileThatWasPutInItsPlace() {
        // The photo was left cut short; before the app is started again the user copies another
        // one over it, under the same name. Which is what it then is, however it begins.
        val another = "a different photo that now has this name".toByteArray()
        val replacements = listOf(another, new.copyOf(10) + another, new + another, old.copyOf(old.size - 1), old + 1)
        for (replacement in replacements) {
            dir.deleteRecursively()
            docs[uri] = old
            failTwice(new)
            docs[uri] = replacement
            val rescueDir = temp.newFolder()
            val sink = FakeSink(docs)

            val recovered = journal(sink, rescueInto(rescueDir)).recover().single()

            assertEquals(State.REPLACED, recovered.state)
            assertEquals("photo.jpg", recovered.name)
            assertArrayEquals("the file there now is left alone", replacement, docs[uri])
            assertEquals(0, sink.writes)
            assertArrayEquals("the content of the save is kept for the user", new, File(recovered.detail!!).readBytes())
            assertTrue(leftovers().isEmpty())
        }
    }

    @Test
    fun aSaveOfAReplacedFileIsKeptUntilItsContentCanBeSetAside() {
        val another = "a different photo that now has this name".toByteArray()
        failTwice(new)
        docs[uri] = another
        val sink = FakeSink(docs)

        val today = journal(sink).recover().single() // nowhere to put it today
        assertEquals(State.PENDING, today.state)
        assertEquals(0, sink.writes)
        assertArrayEquals(another, docs[uri])
        assertEquals(listOf("data", "journal"), leftovers())

        val tomorrow = journal(sink, rescueInto(temp.newFolder("recovered"))).recover().single()
        assertEquals(State.REPLACED, tomorrow.state)
        assertArrayEquals(another, docs[uri])
    }

    @Test
    fun beforeTheNextWriteASaveOfAReplacedFileIsGivenUpAndTheMessageSaysWhereItsContentIs() {
        val another = "a different photo that now has this name".toByteArray()
        failTwice(new)
        docs[uri] = another
        val rescueDir = temp.newFolder("recovered")
        val sink = FakeSink(docs)

        // Without anywhere to put the content the save stays, and so nothing may be written.
        try {
            journal(sink).finish(uri)
            fail("a write was let through with the save still there")
        } catch (e: IOException) {
            assertTrue(e.message, e.message!!.contains("could not be set aside yet"))
        }
        assertEquals(listOf("data", "journal"), leftovers())

        try {
            journal(sink, rescueInto(rescueDir)).finish(uri)
            fail("the user was not told")
        } catch (e: IOException) {
            assertTrue(e.message, e.message!!.contains("has been replaced with another one"))
            assertTrue(e.message, e.message!!.contains(File(rescueDir, "photo.jpg").path))
        }
        assertArrayEquals(new, File(rescueDir, "photo.jpg").readBytes())
        assertArrayEquals(another, docs[uri])
        assertEquals(0, sink.writes)
        assertTrue(leftovers().isEmpty())

        // The next attempt finds nothing in the way.
        journal(sink, rescueInto(rescueDir)).finish(uri)
        assertArrayEquals(another, docs[uri])
    }

    @Test
    fun aDocumentIsRecognisedThroughAnyOfItsUnfinishedSaves() {
        // Two saves, the second made from what the first left; completing the first again fails
        // part-way. What the document then holds is a part of the first, which the second knows
        // nothing of – and it is still the same photo.
        val first = "first unfinished save".toByteArray()
        val second = "second unfinished save, the later one".toByteArray()
        failTwice(first)
        failTwice(second)
        age(first, 1_000_000L)
        age(second, 2_000_000L)
        docs[uri] = first.copyOf(12)

        assertEquals(listOf(State.FINISHED, State.FINISHED), journal(FakeSink(docs)).recover().map { it.state })
        assertArrayEquals(second, docs[uri])
    }

    // ---- an unfinished save and what is written to the same document afterwards ----------------

    /** A commit of [content] that fails both attempts and so stays in the journal. */
    // ---- another app in between, and a folder that cannot be looked into --------------------------

    private fun refused(block: () -> Unit): Exception = try {
        block()
        throw AssertionError("expected a failure")
    } catch (e: Exception) {
        e
    }

    @Test
    fun aSaveIsRefusedWhenTheFileWasReplacedWhileItsNewVersionWasBeingMade() {
        // The new version was made from a copy; before it is written another app puts a
        // different photo there. The lock the app writes under does not hold other apps off.
        val another = "a different photo that now has this name".toByteArray()
        val sink = FakeSink(docs)
        val journal = journal(sink)
        val content = work(journal)
        val found = ContentDigest.of(old.inputStream())
        docs[uri] = another

        val error = refused { journal.commit(uri, "photo.jpg", content, found) }

        assertTrue(error.message, error.message!!.startsWith("The file was changed while its new version was being prepared"))
        assertArrayEquals(another, docs[uri])
        assertEquals(0, sink.writes)
        assertEquals("the new version is handed back, and nothing is left to be written later", listOf("work"), leftovers())
        assertArrayEquals(new, content.readBytes())
        assertTrue(journal.recover().isEmpty())
        assertArrayEquals(another, docs[uri])
    }

    @Test
    fun aSaveIsNotStartedWhenTheFileCannotBeReadFirst() {
        val sink = FakeSink(docs).apply { away = true }
        val journal = journal(sink)

        val content = work(journal)

        refused { journal.save(uri, content) }

        assertEquals(0, sink.writes)
        assertEquals("handed back, with no entry and no copy beside it", listOf("work"), leftovers())
        assertArrayEquals(new, content.readBytes())
    }

    @Test
    fun anUndoThatIsRefusedBeforeAnythingWasWrittenKeepsItsCopyOfTheOriginal() {
        // The copy an undo hands over is the only one of the original. While nothing has been
        // written to the document, a failure must not cost it: the undo can be tried again.
        val another = "a different photo that now has this name".toByteArray()
        for (obstacle in listOf("changed", "away")) {
            val sink = FakeSink(docs)
            val journal = journal(sink)
            val original = File(temp.root, "$obstacle.orig").also { it.writeBytes(old) }
            val found = ContentDigest.of(docs.getValue(uri).inputStream())
            if (obstacle == "changed") docs[uri] = another else sink.away = true

            refused { journal.commit(uri, "photo.jpg", original, found) }

            assertEquals(obstacle, 0, sink.writes)
            assertTrue(obstacle, original.isFile)
            assertArrayEquals(obstacle, old, original.readBytes())
            assertTrue(obstacle, leftovers().isEmpty())
        }
    }

    @Test
    fun anUndoWhoseEntryCannotBePutDownKeepsItsCopyOfTheOriginalToo() {
        // The folder stops taking files after the copy has moved into it: no entry can be
        // written, so nothing may be written to the document, and the copy goes back.
        val probe = temp.newFolder("probe")
        assumeTrue(probe.setWritable(false) && !probe.canWrite()) // not when the tests run as root
        val sink = FakeSink(docs)
        val journal = journal(sink)
        journal.save(uri, work(journal)) // the folder exists from here on
        val written = docs.getValue(uri)
        val original = temp.newFile("1.orig").also { it.writeBytes(old) }
        sink.beforeRead = { dir.setWritable(false) }
        try {
            refused { journal.save(uri, original) }
        } finally {
            dir.setWritable(true)
        }

        assertEquals("only the first save wrote", 1, sink.writes)
        assertArrayEquals(written, docs[uri])
        assertTrue(original.isFile)
        assertArrayEquals(old, original.readBytes())
        assertFalse("no entry that would be completed at the next start", leftovers().contains("journal"))
        sink.beforeRead = {}
        assertTrue(journal.recover().isEmpty())
        assertArrayEquals(written, docs[uri])
    }

    @Test
    fun theLastLookAtTheDocumentComesRightBeforeTheWrite() {
        // Reading the new version through takes long for a large video. Done between the look at
        // the document and the write, it would give another app all that time to change it unseen.
        val sink = FakeSink(docs)
        val journal = ReplaceJournal(dir, sink, { _, _ -> null }) { sink.events += "digest of the new version"; ContentDigest.of(it) }

        journal.save(uri, work(journal))

        assertEquals(listOf("digest of the new version", "read", "write"), sink.events.take(3))
        assertFalse("not taken again later", sink.events.drop(3).contains("digest of the new version"))
        assertArrayEquals(new, docs[uri])
    }

    @Test
    fun theSecondAttemptOfASaveIsNotMadeOverAFileItDoesNotRecognise() {
        // The first attempt fails, and what is there afterwards is neither what the save found
        // nor a part of its own content.
        val another = "a different photo that now has this name".toByteArray()
        val sink = FakeSink(docs).apply { failures = 1; leftByAFailure = another }
        val journal = journal(sink)

        val error = refused { journal.save(uri, work(journal)) }

        assertTrue(error.message, error.message!!.contains("the file no longer holds what this save found or left in it"))
        assertEquals("no second write", 1, sink.writes)
        assertArrayEquals(another, docs[uri])
        // The save is kept, and judged again on the next start.
        assertEquals(listOf("data", "journal"), leftovers())
        val rescueDir = temp.newFolder()
        assertEquals(State.REPLACED, journal(FakeSink(docs), rescueInto(rescueDir)).recover().single().state)
        assertArrayEquals(another, docs[uri])
    }

    @Test
    fun aJournalFolderThatCannotBeListedIsLeftAloneAndNothingIsWritten() {
        failTwice(new)
        val halfWritten = docs.getValue(uri)
        org.junit.Assume.assumeTrue(dir.setReadable(false) && dir.listFiles() == null)
        try {
            val sink = FakeSink(docs)

            assertTrue(journal(sink).recover().isEmpty())
            val error = refused { journal(sink).finish(uri) }

            assertTrue(error.message, error.message!!.startsWith("The unfinished saves cannot be looked up right now"))
            assertEquals(0, sink.writes)
            assertArrayEquals(halfWritten, docs[uri])
        } finally {
            assertTrue(dir.setReadable(true))
        }
        // Nothing was cleared away meanwhile: the save is completed once the folder reads again.
        assertEquals(listOf("data", "journal"), leftovers())
        assertEquals(State.FINISHED, journal(FakeSink(docs)).recover().single().state)
        assertArrayEquals(new, docs[uri])
    }

    @Test
    fun aJournalFolderThatDoesNotExistYetHoldsNothing() {
        assertFalse(dir.exists())
        val sink = FakeSink(docs)

        journal(sink).finish(uri)

        assertTrue(journal(sink).recover().isEmpty())
        assertEquals(0, sink.writes)
    }

    @Test
    fun recoveryCutShortBetweenTwoSavesOfOneDocumentIsTakenUpAgain() {
        // Two saves, the second made from what the first left. The first is completed, and then
        // the storage goes away. The document now holds the whole of the first, which the second
        // knows nothing of: it found only a part of it.
        val first = "first unfinished save".toByteArray()
        val second = "second unfinished save, the later one".toByteArray()
        failTwice(first)
        failTwice(second)
        age(first, 1_000_000L)
        age(second, 2_000_000L)
        docs[uri] = first.copyOf(5)

        val cutShort = journal(FakeSink(docs).apply { goesAwayAfter = 1 }).recover()

        assertEquals(listOf(State.FINISHED, State.PENDING), cutShort.map { it.state })
        assertArrayEquals(first, docs[uri])
        assertEquals("both saves are kept", listOf("data", "data", "journal", "journal"), leftovers())

        assertEquals(listOf(State.FINISHED, State.FINISHED), journal(FakeSink(docs)).recover().map { it.state })
        assertArrayEquals(second, docs[uri])
        assertTrue(leftovers().isEmpty())
    }

    @Test
    fun finishingCutShortBetweenTwoSavesOfOneDocumentIsTakenUpAgain() {
        val first = "first unfinished save".toByteArray()
        val second = "second unfinished save, the later one".toByteArray()
        failTwice(first)
        failTwice(second)
        age(first, 1_000_000L)
        age(second, 2_000_000L)
        docs[uri] = first.copyOf(5)

        refused { journal(FakeSink(docs).apply { goesAwayAfter = 1 }).finish(uri) }

        assertArrayEquals(first, docs[uri])
        assertEquals(listOf("data", "data", "journal", "journal"), leftovers())

        journal(FakeSink(docs)).finish(uri)
        assertArrayEquals(second, docs[uri])
        assertTrue(leftovers().isEmpty())
    }

    private fun failTwice(content: ByteArray, target: String = uri) {
        val journal = journal(FakeSink(docs).apply { failures = 2 })
        val file = journal.newWorkFile().also { it.writeBytes(content) }
        assertTrue(runCatching { journal.save(target, file) }.isFailure)
    }

    @Test
    fun finishingCompletesAnUnfinishedSaveBeforeTheNextWrite() {
        failTwice(new)
        assertEquals(5, docs[uri]!!.size) // the document is damaged for now

        val sink = FakeSink(docs)
        journal(sink).finish(uri)

        assertArrayEquals(new, docs[uri])
        assertTrue(leftovers().isEmpty())
        assertEquals(1, sink.writes)
    }

    @Test
    fun aSaveMadeAfterFinishingIsNotOverwrittenOnTheNextStart() {
        val later = "the photo as saved again, later".toByteArray()
        failTwice(new)

        val journal = journal(FakeSink(docs))
        journal.finish(uri)
        journal.save(uri, journal.newWorkFile().also { it.writeBytes(later) })

        val sink = FakeSink(docs)
        assertTrue(journal(sink).recover().isEmpty()) // "the next start" has nothing left to repeat
        assertEquals(0, sink.writes)
        assertArrayEquals(later, docs[uri])
    }

    @Test
    fun aSaveThatStillCannotBeFinishedIsReportedAndKept() {
        failTwice(new)

        try {
            journal(FakeSink(docs).apply { failures = 1 }).finish(uri)
            fail("an unfinished save must stop the next write")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("still unfinished"))
            assertTrue(e.message!!.contains("storage went away"))
        }
        assertEquals(listOf("data", "journal"), leftovers())

        assertEquals(State.FINISHED, journal(FakeSink(docs)).recover().single().state)
        assertArrayEquals(new, docs[uri])
    }

    @Test
    fun finishingLeavesTheSavesOfOtherDocumentsAlone() {
        val other = "content://docs/other.jpg"
        docs[other] = old
        failTwice(new)

        val sink = FakeSink(docs)
        journal(sink).finish(other)

        assertEquals(0, sink.writes)
        assertEquals(listOf("data", "journal"), leftovers())
        assertArrayEquals(old, docs[other])
    }

    /** Makes the unfinished save holding [content] as old as [millis] says. */
    private fun age(content: ByteArray, millis: Long) {
        val journal = dir.listFiles().orEmpty().single {
            it.name.endsWith(".journal") && File(dir, it.name.removeSuffix(".journal") + ".data").readBytes().contentEquals(content)
        }
        assertTrue(journal.setLastModified(millis))
    }

    @Test
    fun anUnfinishedSaveIsFoundThroughAnotherPickedFolder() {
        // Saved through the folder DCIM; the next write to the photo comes through DCIM/Camera.
        docs[camera] = old
        failTwice(new, target = throughDcim)
        assertEquals(5, docs[camera]!!.size)

        val sink = FakeSink(docs)
        journal(sink).finish(throughCamera)

        assertArrayEquals(new, docs[camera])
        assertEquals("completed through the address the caller holds now", listOf(throughCamera), sink.targets)
        assertTrue(leftovers().isEmpty())
        // ... so the next start has nothing left to write over what is saved after this.
        assertTrue(journal(FakeSink(docs)).recover().isEmpty())
    }

    // A file of Documents under the two ids the storage provider has for it.
    private val throughDocuments = "$storage/tree/home%3A/document/home%3AIMG_1.jpg"
    private val underTheVolume = "$storage/tree/primary%3A/document/primary%3ADocuments%2FIMG_1.jpg"

    @Test
    fun anUnfinishedSaveOfAFileOfDocumentsIsFoundUnderItsOtherId() {
        val document = DocumentKey.of(underTheVolume)
        docs[document] = old
        failTwice(new, target = throughDocuments)

        journal(FakeSink(docs)).finish(underTheVolume)

        assertArrayEquals(new, docs[document])
        assertTrue(leftovers().isEmpty())
    }

    /**
     * What an earlier version of the app could leave, for which the two ids were two files: a
     * save of one photo, unfinished, and one of another photo that was put in its place
     * meanwhile. By now the first photo is back. Returns the document.
     */
    private fun savesOfTwoPhotosInOnePlace(first: ByteArray, second: ByteArray): String {
        val document = DocumentKey.of(underTheVolume)
        docs[document] = old
        failTwice(first, target = throughDocuments)
        docs[document] = "another photo altogether, put there since".toByteArray()
        failTwice(second, target = underTheVolume)
        age(first, 1_000_000L)
        age(second, 2_000_000L)
        docs[document] = old
        return document
    }

    @Test
    fun aSaveMadeUnderTheOtherIdDoesNotVouchForOneOfAnotherPhoto() {
        val first = "the first photo with its new date".toByteArray()
        val second = "another photo altogether with its new date".toByteArray()
        val document = savesOfTwoPhotosInOnePlace(first, second)
        val rescueDir = temp.newFolder("recovered")

        val states = journal(FakeSink(docs), rescueInto(rescueDir)).recover().map { it.state }

        assertEquals(listOf(State.FINISHED, State.REPLACED), states)
        assertArrayEquals("the first photo was overwritten with the other one", first, docs[document])
        assertArrayEquals(second, File(rescueDir, "photo.jpg").readBytes())
        assertTrue(leftovers().isEmpty())
    }

    @Test
    fun norDoesItBeforeTheNextWriteAndTheOtherSaveIsStillCompleted() {
        val first = "the first photo with its new date".toByteArray()
        val second = "another photo altogether with its new date".toByteArray()
        // As the first save found the photo, and cut short by it.
        for (there in listOf(old, first.copyOf(9))) {
            dir.deleteRecursively()
            val document = savesOfTwoPhotosInOnePlace(first, second)
            docs[document] = there

            // With nowhere to put the copy both saves stay.
            assertTrue(refused { journal(FakeSink(docs)).finish(underTheVolume) }.message!!.contains("could not be set aside yet"))
            assertEquals(listOf("data", "data", "journal", "journal"), leftovers())

            val rescued = ArrayList<String>()
            val journal = journal(FakeSink(docs), rescue = { name, data -> rescued += String(data.readBytes()); File(temp.root, "kept_$name") })
            val message = refused { journal.finish(underTheVolume) }.message!!

            assertTrue(message, message.contains("it does not go with what the file holds now. The copy from that save was kept as ") && "kept_photo.jpg" in message)
            assertEquals(listOf(String(second)), rescued)
            assertArrayEquals("nothing was to be written this time", there, docs[document])
            assertEquals("the save that can make the photo whole was given up", listOf("data", "journal"), leftovers())

            journal.finish(underTheVolume) // the next attempt
            assertArrayEquals(first, docs[document])
            assertEquals(1, rescued.size)
            assertTrue(leftovers().isEmpty())
        }
    }

    /** Turns the record of the save of [content] into one of the oldest format, which does not say what the save found. */
    private fun recordedTheOldWay(content: ByteArray, target: String) {
        val data = dir.listFiles().orEmpty().single { it.name.endsWith(".data") && it.readBytes().contentEquals(content) }
        val entry = File(dir, data.name.removeSuffix(".data") + ".journal")
        val made = entry.lastModified()
        entry.writeText("1\n$target\n${content.size}\nphoto.jpg")
        assertTrue(entry.setLastModified(made))
    }

    @Test
    fun aSaveThatDoesNotSayWhatItFoundDoesNotGoOverAPhotoAnotherSaveRecognises() {
        val first = "the first photo with its new date".toByteArray()
        val second = "another photo altogether with its new date".toByteArray()
        // The other photo as its save left it: whole, and cut short.
        for (there in listOf(second, second.copyOf(9))) {
            for (onStart in listOf(true, false)) {
                dir.deleteRecursively()
                val document = savesOfTwoPhotosInOnePlace(first, second)
                recordedTheOldWay(first, throughDocuments)
                docs[document] = there
                val rescued = ArrayList<String>()
                val journal = journal(FakeSink(docs), rescue = { name, data -> rescued += String(data.readBytes()); File(temp.root, "kept_$name") })

                if (onStart) {
                    assertEquals(listOf(State.REPLACED, State.FINISHED), journal.recover().map { it.state })
                } else {
                    refused { journal.finish(underTheVolume) }
                    assertArrayEquals("nothing was to be written this time", there, docs[document])
                    journal.finish(underTheVolume) // the next attempt
                }

                assertEquals("the photo that is there was overwritten", String(second), String(docs[document]!!))
                assertEquals(listOf(String(first)), rescued)
                assertTrue(leftovers().isEmpty())
            }
        }
    }

    @Test
    fun suchASaveIsStillCompletedOverABeginningOfItsOwnContent() {
        val first = "the first photo with its new date".toByteArray()
        val second = "another photo altogether with its new date".toByteArray()
        val document = savesOfTwoPhotosInOnePlace(first, second)
        recordedTheOldWay(first, throughDocuments)
        docs[document] = first.copyOf(9)
        val rescueDir = temp.newFolder("recovered")

        val states = journal(FakeSink(docs), rescueInto(rescueDir)).recover().map { it.state }

        assertEquals(listOf(State.FINISHED, State.REPLACED), states)
        assertArrayEquals(first, docs[document])
        assertArrayEquals(second, File(rescueDir, "photo.jpg").readBytes())
        assertTrue(leftovers().isEmpty())
    }

    @Test
    fun amongSavesOfTwoPhotosNoneGoesOverAFileThatNeitherRecognises() {
        val first = "the first photo with its new date".toByteArray()
        val second = "another photo altogether with its new date".toByteArray()
        val document = savesOfTwoPhotosInOnePlace(first, second)
        recordedTheOldWay(first, throughDocuments)
        val third = "a third one, which no save knows".toByteArray()
        docs[document] = third
        val rescued = ArrayList<String>()
        val sink = FakeSink(docs)

        val states = journal(sink, rescue = { name, data -> rescued += String(data.readBytes()); File(temp.root, "kept_$name") }).recover().map { it.state }

        assertEquals(listOf(State.REPLACED, State.REPLACED), states)
        assertEquals(0, sink.writes)
        assertArrayEquals(third, docs[document])
        assertEquals(listOf(String(first), String(second)), rescued)
        assertTrue(leftovers().isEmpty())
    }

    @Test
    fun twoSavesOfOnePhotoUnderItsTwoIdsAreBothCompleted() {
        val document = DocumentKey.of(underTheVolume)
        val first = "the photo with its first new date".toByteArray()
        val second = "its later date is what the photo is to have".toByteArray()
        // Both made from the photo as it was; or the later one from what the earlier had written
        // after all, only without getting to say so.
        for (foundByTheSecond in listOf(old, first)) {
            // Untouched; completed as far as the first one, and then interrupted; cut short by either.
            for (there in listOf(old, first, first.copyOf(9), second.copyOf(9))) {
                for (onStart in listOf(true, false)) {
                    dir.deleteRecursively()
                    docs[document] = old
                    failTwice(first, target = throughDocuments)
                    docs[document] = foundByTheSecond
                    failTwice(second, target = underTheVolume)
                    age(first, 1_000_000L)
                    age(second, 2_000_000L)
                    docs[document] = there

                    val journal = journal(FakeSink(docs))
                    if (onStart) assertEquals(listOf(State.FINISHED, State.FINISHED), journal.recover().map { it.state }) else journal.finish(underTheVolume)

                    assertEquals("the later date is gone", String(second), String(docs[document]!!))
                    assertTrue(leftovers().isEmpty())
                }
            }
        }
    }

    @Test
    fun norWhenTheWholePhotoHasALaterSaveOfItsOwn() {
        val document = DocumentKey.of(underTheVolume)
        val whole = "the whole photo with its new date".toByteArray()
        val madeFromIt = "what was left of it, with another date".toByteArray()
        val later = "the whole photo, dated once more".toByteArray()
        docs[document] = old
        failTwice(whole, target = throughDocuments)
        docs[document] = whole.copyOf(9)
        failTwice(madeFromIt, target = underTheVolume)
        docs[document] = old
        failTwice(later, target = throughDocuments)
        age(whole, 1_000_000L)
        age(madeFromIt, 2_000_000L)
        age(later, 3_000_000L)
        docs[document] = whole.copyOf(9)
        val rescueDir = temp.newFolder("recovered")

        val states = journal(FakeSink(docs), rescueInto(rescueDir)).recover().map { it.state }

        assertEquals(listOf(State.FINISHED, State.REPLACED, State.FINISHED), states)
        assertEquals(String(later), String(docs[document]!!))
        assertEquals(String(madeFromIt), File(rescueDir, "photo.jpg").readText())
    }

    @Test
    fun aSaveMadeFromAPhotoCutShortDoesNotGoOverTheWholeOne() {
        val document = DocumentKey.of(underTheVolume)
        val whole = "the whole photo with its new date".toByteArray()
        val cutShort = whole.copyOf(9)
        val madeFromIt = "what was left of it, with another date".toByteArray()
        for (onStart in listOf(true, false)) {
            dir.deleteRecursively()
            docs[document] = old
            failTwice(whole, target = throughDocuments)
            docs[document] = cutShort
            failTwice(madeFromIt, target = underTheVolume)
            age(whole, 1_000_000L)
            age(madeFromIt, 2_000_000L)
            docs[document] = cutShort // the second save never got to write anything

            val rescued = ArrayList<String>()
            val journal = journal(FakeSink(docs), rescue = { name, data -> rescued += String(data.readBytes()); File(temp.root, "kept_$name") })
            if (onStart) {
                assertEquals(listOf(State.FINISHED, State.REPLACED), journal.recover().map { it.state })
            } else {
                refused { journal.finish(underTheVolume) }
                journal.finish(underTheVolume)
            }

            assertEquals("the whole photo is gone", String(whole), String(docs[document]!!))
            assertEquals(listOf(String(madeFromIt)), rescued)
            assertTrue(leftovers().isEmpty())
        }
    }

    @Test
    fun aLaterSaveWaitsWhileAnEarlierOneOfTheSameDocumentCannotBeCompleted() {
        val first = "first unfinished save".toByteArray()
        val second = "second unfinished save, the later one".toByteArray()
        // The same address twice, and one photo through two picked folders.
        for ((earlier, later) in listOf(uri to uri, throughDcim to throughCamera)) {
            val document = DocumentKey.of(earlier)
            dir.deleteRecursively()
            docs[document] = old
            failTwice(first, target = earlier)
            failTwice(second, target = later)
            age(first, 1_000_000L)
            age(second, 2_000_000L)

            // The next start: the storage fails once more, on the earlier save. Completing the
            // later one now would leave the earlier one to be written over it the start after.
            val sink = FakeSink(docs).apply { failures = 1 }
            assertEquals(listOf(State.PENDING), journal(sink).recover().map { it.state })
            assertEquals(1, sink.writes)
            assertEquals(listOf("data", "data", "journal", "journal"), leftovers())

            // The start after that: both, in the order they were made.
            assertEquals(listOf(State.FINISHED, State.FINISHED), journal(FakeSink(docs)).recover().map { it.state })
            assertArrayEquals(second, docs[document])
            assertTrue(leftovers().isEmpty())
        }
    }

    @Test
    fun aSaveOfAnotherDocumentDoesNotWaitForOneThatCannotBeCompleted() {
        val other = "content://docs/other.jpg"
        docs[other] = old
        failTwice(new)
        failTwice("the other photo, rewritten".toByteArray(), target = other)
        age(new, 1_000_000L)
        age("the other photo, rewritten".toByteArray(), 2_000_000L)

        val states = journal(FakeSink(docs).apply { failures = 1 }).recover().map { it.state }

        assertEquals(listOf(State.PENDING, State.FINISHED), states)
        assertArrayEquals("the other photo, rewritten".toByteArray(), docs[other])
        assertEquals(listOf("data", "journal"), leftovers())
    }

    @Test
    fun unfinishedSavesOfOneDocumentAreRepeatedOldestFirst() {
        val first = "first unfinished save".toByteArray()
        val second = "second unfinished save, the later one".toByteArray()

        // Whichever entry is older is applied first, so the later save is what the document ends up with.
        // Several rounds, because the entries have random names: an order by name would get a single round right half the time.
        for (round in 0 until 8) {
            val firstIsOlder = round % 2 == 0
            dir.deleteRecursively()
            docs[uri] = old
            failTwice(first)
            failTwice(second)
            val journals = dir.listFiles().orEmpty().filter { it.name.endsWith(".journal") }
            assertEquals(2, journals.size)
            for (journal in journals) {
                val holdsFirst = File(dir, journal.name.removeSuffix(".journal") + ".data").readBytes().contentEquals(first)
                assertTrue(journal.setLastModified(if (holdsFirst == firstIsOlder) 1_000_000L else 2_000_000L))
            }

            val recovered = journal(FakeSink(docs)).recover()

            assertEquals(listOf(State.FINISHED, State.FINISHED), recovered.map { it.state })
            assertArrayEquals(if (firstIsOlder) second else first, docs[uri])
            assertTrue(leftovers().isEmpty())
        }
    }
}
