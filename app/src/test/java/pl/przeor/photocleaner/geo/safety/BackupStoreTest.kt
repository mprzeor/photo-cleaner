package pl.przeor.photocleaner.geo.safety

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class BackupStoreTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val dir: File by lazy { File(temp.root, "backups") }

    private fun armed(store: BackupStore, target: String = "content://doc/1", name: String = "IMG_1.jpg"): BackupStore.Entry =
        store.open(target, name, BackupStore.Kind.WHOLE_FILE).also {
            store.stage(it) { out -> out.write(byteArrayOf(1, 2, 3)) }
            store.arm(it)
        }

    /**
     * Makes the copy of [entry] one that will not go away: it leaves as it came, under the name
     * it was staged with, and something that cannot be written over sits there.
     */
    private fun stuck(entry: BackupStore.Entry) {
        assertTrue(File(dir, "${entry.id}.part/stuck").mkdirs())
    }

    @Test
    fun `an entry that was never armed is not an interrupted write and is swept`() {
        val store = BackupStore(dir)
        store.open("content://doc/1", "a.jpg", BackupStore.Kind.WHOLE_FILE)
        val staged = store.open("content://doc/2", "b.jpg", BackupStore.Kind.WHOLE_FILE)
        store.stage(staged) { it.write(byteArrayOf(1)) }

        assertTrue(BackupStore(dir).interrupted().isEmpty())
        BackupStore(dir).sweep()

        assertEquals(emptyList<String>(), dir.list()!!.toList())
    }

    @Test
    fun `an armed entry is an interrupted write that outlives the process and a sweep`() {
        val entry = armed(BackupStore(dir), "content://doc/7", "VID_7.mp4")

        // A new store over the same folder stands for the app starting again.
        val afterRestart = BackupStore(dir)
        afterRestart.sweep()
        val found = afterRestart.interrupted().single()

        assertEquals(entry.id, found.id)
        assertEquals("content://doc/7", found.target)
        assertEquals("VID_7.mp4", found.name)
        assertEquals(BackupStore.Kind.WHOLE_FILE, found.kind)
        assertEquals(listOf<Byte>(1, 2, 3), found.data.readBytes().toList())
    }

    @Test
    fun `a committed entry is kept for an undo until the next commit`() {
        val store = BackupStore(dir)
        val first = armed(store, name = "first.jpg")
        store.commit(first)
        assertTrue(first.isArmed && first.isCommitted)
        assertTrue(store.interrupted().isEmpty())

        val second = armed(store, name = "second.jpg")
        assertTrue("the undo copy must survive while the next write is still running", first.isArmed)
        store.commit(second)

        assertFalse(first.isArmed)
        assertTrue(second.isArmed && second.isCommitted)
    }

    @Test
    fun `a sweep drops the undo copies of verified writes`() {
        val store = BackupStore(dir)
        store.commit(armed(store))

        BackupStore(dir).sweep()

        assertEquals(emptyList<String>(), dir.list()!!.toList())
    }

    @Test
    fun `a verified write keeps its mark when its copy cannot be removed`() {
        // Without the mark the copy would read as an unfinished write, and the next start would
        // take a verified write back. So the copy goes first, and the mark only once it is gone.
        val store = BackupStore(dir)
        val entry = armed(store)
        store.commit(entry)
        stuck(entry)

        BackupStore(dir).sweep()

        assertTrue("the mark went before the copy", File(dir, "${entry.id}.done").exists())
        assertTrue(entry.data.isFile)
        assertTrue(BackupStore(dir).interrupted().isEmpty())
        assertEquals(0, BackupStore(dir).unreadable())
    }

    @Test
    fun `so does a verified write of an earlier version of the app, which has no seal`() {
        dir.mkdirs()
        val id = "0000000000001-earlier"
        File(dir, "$id.meta").writeText("target=content://doc/1\nname=IMG_1.jpg\nkind=WHOLE_FILE\n")
        File(dir, "$id.data").writeBytes(byteArrayOf(1, 2, 3))
        File(dir, "$id.done").writeBytes(byteArrayOf())
        assertTrue(File(dir, "$id.part/stuck").mkdirs()) // a copy that will not go away

        BackupStore(dir).sweep()

        assertTrue("the mark went before the copy", File(dir, "$id.done").exists())
        assertTrue(File(dir, "$id.meta").exists())
        assertTrue(BackupStore(dir).interrupted().isEmpty())
    }

    @Test
    fun `a sweep takes the leftovers of other writes and leaves the copy of an unfinished one`() {
        val store = BackupStore(dir)
        store.commit(armed(store, "content://doc/1"))
        val unfinished = armed(store, "content://doc/2")
        store.open("content://doc/3", "c.jpg", BackupStore.Kind.WHOLE_FILE)

        BackupStore(dir).sweep()

        assertEquals(listOf("${unfinished.id}.data", "${unfinished.id}.meta", "${unfinished.id}.seal"), dir.list()!!.sorted())
    }

    // ---- a backup that is no longer what was put away ---------------------------------------------

    private val backup = ByteArray(5_000) { (it * 11).toByte() }
    private val result = ByteArray(5_100) { (it * 17).toByte() }

    /** An armed entry with the backup and, beside it, what the write is to leave in the file. */
    private fun sealed(store: BackupStore): BackupStore.Entry =
        store.open("content://doc/1", "IMG_1.jpg", BackupStore.Kind.WHOLE_FILE).also {
            store.stage(it) { out -> out.write(backup) }
            store.stageResult(it) { out -> out.write(result) }
            store.arm(it)
        }

    private fun damaged(store: BackupStore, entry: BackupStore.Entry): Boolean =
        try {
            store.verify(entry)
            false
        } catch (e: DamagedBackupException) {
            assertEquals("The safety copy of IMG_1.jpg is damaged", e.message)
            true
        }

    @Test
    fun `an entry passes as long as its files are what was put away`() {
        val store = BackupStore(dir)
        val entry = sealed(store)

        store.verify(entry)
        store.verify(BackupStore(dir).interrupted().single()) // after a restart as well
        store.commit(entry)
        store.verify(entry)
        assertArrayEquals(backup, entry.data.readBytes())
        assertArrayEquals(result, entry.result.readBytes())
    }

    @Test
    fun `a backup that was cut short or changed does not pass`() {
        val store = BackupStore(dir)
        val entry = sealed(store)

        entry.data.writeBytes(backup.copyOf(4_999))
        assertTrue("cut short", damaged(store, entry))
        // The same length, one byte different: only the checksum tells.
        entry.data.writeBytes(backup.copyOf().also { it[2_500] = (it[2_500] + 1).toByte() })
        assertTrue("changed", damaged(store, entry))
        entry.data.writeBytes(backup)
        store.verify(entry)
    }

    @Test
    fun `what is kept beside the backup is covered as well`() {
        // The file is told from another one by it, so it has to be right too.
        val store = BackupStore(dir)
        val entry = sealed(store)

        entry.result.writeBytes(result.copyOf().also { it[0] = (it[0] + 1).toByte() })
        assertTrue("changed", damaged(store, entry))
        assertTrue(entry.result.delete())
        assertTrue("gone", damaged(store, entry))
        entry.result.writeBytes(result)
        store.verify(entry)
    }

    @Test
    fun `an entry whose seal makes no sense does not pass`() {
        val store = BackupStore(dir)
        val entry = sealed(store)
        val seal = File(dir, "${entry.id}.seal")
        val good = seal.readText()

        // The last one is not even something the format can hold: a cut-off escape.
        for (broken in listOf("", "garbage", good.lines().filterNot { it.startsWith("data.sha256") }.joinToString("\n"), "data.size=\\u00zz")) {
            seal.writeText(broken)
            assertTrue("seal: $broken", damaged(store, entry))
        }
        seal.writeText(good)
        store.verify(entry)
    }

    @Test
    fun `something put beside the backup that the seal knows nothing of is not trusted`() {
        val store = BackupStore(dir)
        val entry = armed(store) // sealed with the backup alone
        store.verify(entry)

        File(dir, "${entry.id}.new").writeBytes(byteArrayOf(9, 9, 9))

        assertTrue(damaged(store, entry))
    }

    /** An armed entry as an earlier version of the app left it: its record names no format, and nothing was put down about the backup. */
    private fun ofAnEarlierVersion(store: BackupStore): BackupStore.Entry {
        dir.mkdirs()
        File(dir, "0000000000001-earlier.meta").writeText("target=content\\://doc/1\nname=IMG_1.jpg\nkind=WHOLE_FILE\n")
        File(dir, "0000000000001-earlier.data").writeBytes(backup)
        return store.interrupted().single()
    }

    @Test
    fun `an entry of an earlier version of the app has no seal and passes`() {
        val store = BackupStore(dir)
        val entry = ofAnEarlierVersion(store)

        assertTrue(entry.isLegacy)
        assertEquals("content://doc/1", entry.target)
        store.verify(entry)
        assertTrue(store.condition(entry).let { it.data && it.result })
        assertEquals(null, store.identity(entry))
    }

    @Test
    fun `an entry of this version that has lost its seal does not pass`() {
        // It is not thereby one of an earlier version: its record says that it had a seal.
        val store = BackupStore(dir)
        val entry = sealed(store)
        assertFalse(entry.isLegacy)
        assertFalse(BackupStore(dir).interrupted().single().isLegacy)
        assertTrue(File(dir, "${entry.id}.seal").delete())

        assertTrue(damaged(store, entry))
        assertTrue(damaged(store, BackupStore(dir).interrupted().single()))
        assertTrue(store.condition(entry).let { !it.data && !it.result })
    }

    @Test
    fun `the backup and what is kept beside it are judged each on its own`() {
        val store = BackupStore(dir)
        val entry = sealed(store)
        fun condition() = store.condition(entry).let { it.data to it.result }

        assertEquals(true to true, condition())
        entry.data.writeBytes(backup.copyOf(100))
        assertEquals(false to true, condition())
        entry.result.writeBytes(result.copyOf(100))
        assertEquals(false to false, condition())
        entry.data.writeBytes(backup)
        assertEquals(true to false, condition())
        assertTrue(entry.result.delete())
        assertEquals(true to false, condition())
        File(dir, "${entry.id}.seal").writeText("data.size=\\u00zz")
        assertEquals(false to false, condition())
    }

    // ---- what a patched file is recognised by ------------------------------------------------------

    private val identity = BackupStore.Identity(700_000, 700_064, listOf(100L..139L, 5_000L..5_000L), ByteArray(32) { (it * 9 - 100).toByte() })

    private fun patched(store: BackupStore, identity: BackupStore.Identity?): BackupStore.Entry =
        store.open("content://doc/1", "IMG_1.jpg", BackupStore.Kind.PATCH).also {
            store.stage(it) { out -> out.write(backup) }
            store.stageResult(it) { out -> out.write(result) }
            store.arm(it, identity)
        }

    private fun assertSame(expected: BackupStore.Identity, actual: BackupStore.Identity?) {
        assertEquals(expected.length, actual!!.length)
        assertEquals(expected.limit, actual.limit)
        assertEquals(expected.ranges, actual.ranges)
        assertArrayEquals(expected.sample, actual.sample)
    }

    @Test
    fun `the identity put down with an entry is there after a restart`() {
        val store = BackupStore(dir)
        val entry = patched(store, identity)

        assertSame(identity, store.identity(entry))
        assertSame(identity, BackupStore(dir).identity(BackupStore(dir).interrupted().single()))
        store.verify(entry) // it is beside what is put down about the two files, not instead
    }

    @Test
    fun `an identity without ranges, and an entry without an identity`() {
        val store = BackupStore(dir)
        val bare = BackupStore.Identity(10, 10, emptyList(), byteArrayOf(0, -1, 127, -128))
        assertSame(bare, store.identity(patched(store, bare)))

        dir.deleteRecursively()
        assertEquals(null, store.identity(patched(store, null)))
    }

    @Test
    fun `an identity that can no longer be made out is damage, not the lack of one`() {
        val store = BackupStore(dir)
        val entry = patched(store, identity)
        val seal = File(dir, "${entry.id}.seal")
        val good = seal.readText()

        val broken = listOf(
            good.lines().filterNot { it.startsWith("identity.length") }.joinToString("\n"),
            good.lines().filterNot { it.startsWith("identity.ranges") }.joinToString("\n"),
            good.replace(Regex("identity\\.limit=\\d+"), "identity.limit=many"),
            good.replace(Regex("identity\\.ranges=.*"), "identity.ranges=100-139,x-9"),
            good.replace(Regex("identity\\.sha256=.."), "identity.sha256=zz"),
            "identity.sha256=\\u00zz",
        )
        for (text in broken) {
            seal.writeText(text)
            try {
                store.identity(entry)
                throw AssertionError("made something of: $text")
            } catch (e: DamagedBackupException) {
                // expected
            }
        }
        seal.writeText(good)
        assertSame(identity, store.identity(entry))
    }

    @Test
    fun `reopening with a new identity replaces the old one and nothing else`() {
        val store = BackupStore(dir)
        val entry = patched(store, identity)
        store.commit(entry)
        val later = BackupStore.Identity(700_000, 700_064, listOf(100L..139L), ByteArray(32) { 7 })

        store.reopen(entry, later)

        assertSame(later, store.identity(entry))
        store.verify(entry)
        assertEquals(entry.id, BackupStore(dir).interrupted().single().id)
        assertEquals(listOf("data", "meta", "new", "seal"), dir.list()!!.map { it.substringAfter('.') }.sorted())
    }

    // ---- an entry that is put out of the way ----------------------------------------------------------

    @Test
    fun `an entry in quarantine is kept whole and is no longer an unfinished write`() {
        val store = BackupStore(dir)
        val entry = sealed(store)

        assertTrue(store.quarantine(entry))

        assertTrue(entry.isQuarantined)
        assertTrue(BackupStore(dir).interrupted().isEmpty())
        assertEquals(0, BackupStore(dir).unreadable())
        BackupStore(dir).sweep()
        assertEquals(listOf("data", "held", "meta", "new", "seal"), dir.list()!!.map { it.substringAfter('.') }.sorted())
        assertArrayEquals(backup, entry.data.readBytes())
        assertArrayEquals(result, entry.result.readBytes())
    }

    @Test
    fun `only the newest entries in quarantine are kept`() {
        val store = BackupStore(dir)
        dir.mkdirs()
        val ids = (1..23).map { String.format("%013d-quarant%02d", it, it) }
        for (id in ids) {
            File(dir, "$id.meta").writeText("format=2\ntarget=t\nname=n\nkind=PATCH\n")
            File(dir, "$id.data").writeBytes(byteArrayOf(1))
            File(dir, "$id.held").writeBytes(byteArrayOf())
        }
        val unfinished = armed(store)

        store.sweep()

        assertEquals(ids.takeLast(20), dir.list()!!.filter { it.endsWith(".held") }.map { it.removeSuffix(".held") }.sorted())
        assertEquals(ids.takeLast(20), dir.list()!!.filter { it.endsWith(".data") && "quarant" in it }.map { it.removeSuffix(".data") }.sorted())
        assertEquals(unfinished.id, store.interrupted().single().id)
        assertEquals(20 * 3 + 3, dir.list()!!.size)
    }

    @Test
    fun `one that lost its backup stays however many newer ones there are, and takes no place from them`() {
        val store = BackupStore(dir)
        dir.mkdirs()
        fun held(n: Int, vararg parts: String): String = String.format("%013d-quarant%02d", n, n).also { id ->
            File(dir, "$id.meta").writeText("format=2\ntarget=t\nname=n\nkind=WHOLE_FILE\n")
            for (part in parts) File(dir, "$id.$part").writeBytes(result)
            File(dir, "$id.held").writeBytes(byteArrayOf())
        }
        val onlyCopies = listOf(held(1, "seal", "new"), held(2, "seal", "new"))
        val nothingLeft = held(3, "seal") // no photo in it: this one goes by its age, as any other
        val others = (4..24).map { held(it, "seal", "data", "new") }

        store.sweep()

        val kept = dir.list()!!.filter { it.endsWith(".held") }.map { it.removeSuffix(".held") }.sorted()
        assertEquals(onlyCopies + others.takeLast(20), kept)
        assertFalse(nothingLeft in kept)
        for (id in onlyCopies) assertArrayEquals(result, File(dir, "$id.new").readBytes())
    }

    @Test
    fun `an entry that cannot be marked stays an unfinished write`() {
        val store = BackupStore(dir)
        val entry = armed(store)
        assertTrue(File(dir, "${entry.id}.held").mkdir())

        assertFalse(store.quarantine(entry))

        assertFalse(entry.isQuarantined)
        assertEquals(entry.id, store.interrupted().single().id)
        store.sweep()
        assertTrue(entry.isArmed)
    }

    @Test
    fun `an entry without anything kept beside the backup is sealed for the backup alone`() {
        val store = BackupStore(dir)
        val entry = armed(store)

        store.verify(entry)
        entry.data.writeBytes(byteArrayOf(1, 2, 4))
        assertTrue(damaged(store, entry))
    }

    @Test
    fun `a backup that cannot be read right now is not thereby damaged`() {
        val store = BackupStore(dir)
        val entry = sealed(store)
        assumeTrue(entry.data.setReadable(false) && !entry.data.canRead()) // not when the tests run as root

        try {
            store.verify(entry)
            throw AssertionError("a backup that did not read passed")
        } catch (e: DamagedBackupException) {
            throw AssertionError("a backup that did not read was called damaged")
        } catch (e: java.io.IOException) {
            // expected: it stays for the next attempt
        } finally {
            entry.data.setReadable(true)
        }
        store.verify(entry)
    }

    @Test
    fun `a mark that cannot be put down fails the commit`() {
        val store = BackupStore(dir)
        val entry = armed(store)
        assertTrue(File(dir, "${entry.id}.done").mkdir()) // stands for a storage that will not take the mark

        try {
            store.commit(entry)
            throw AssertionError("a write without its mark was reported as complete")
        } catch (e: java.io.IOException) {
            assertEquals("Cannot record that the write is complete", e.message)
        }
    }

    @Test
    fun `what sits in the place of a mark without being one makes no write a verified one`() {
        // Everything that asks has to get the same answer: the commit, the list of unfinished writes, the sweep.
        val store = BackupStore(dir)
        val entry = armed(store)
        assertTrue(File(dir, "${entry.id}.done").mkdir())

        assertFalse(entry.isCommitted)
        assertEquals(entry.id, BackupStore(dir).interrupted().single().id)
        BackupStore(dir).sweep()
        assertTrue("its copy was swept as that of a verified write", entry.isArmed)
        // Nor is it dropped as the undo copy of an earlier write when the next one is verified.
        store.commit(armed(store, "content://doc/2"))
        assertTrue(entry.isArmed)

        assertTrue(store.discard(entry))
        assertEquals(1, dir.list()!!.count { it.endsWith(".meta") })
    }

    @Test
    fun `an entry whose copy cannot be removed keeps everything else`() {
        // Left with its copy and without its mark it would read as an unfinished write; without
        // its seal, as one that needs no checking.
        val store = BackupStore(dir)
        val entry = sealed(store)
        store.commit(entry)
        stuck(entry)

        assertFalse(store.discard(entry))

        assertEquals(listOf("data", "done", "meta", "new", "part", "seal"), dir.list()!!.map { it.substringAfter('.') }.sorted())
        assertArrayEquals(backup, entry.data.readBytes())
        assertTrue(entry.isCommitted)

        // The same when it goes as the undo copy of an earlier write.
        store.commit(armed(store, "content://doc/2"))
        assertTrue(entry.isCommitted)
        assertTrue(File(dir, "${entry.id}.seal").exists() && entry.result.exists())
        assertTrue(BackupStore(dir).interrupted().isEmpty())
    }

    // ---- when the folder or a record cannot be read right now -----------------------------------------

    @Test
    fun `a record that cannot be read right now is told from one that is damaged`() {
        val store = BackupStore(dir)
        val readable = armed(store, "content://doc/1")
        Thread.sleep(3)
        val unread = armed(store, "content://doc/2")
        val record = File(dir, "${unread.id}.meta")
        val bytes = record.readBytes()
        assertTrue(record.delete() && record.mkdir()) // it is there and does not read

        val pending = store.pending()
        assertEquals(listOf(readable.id), pending.entries.map { it.id })
        assertEquals(listOf(unread.id), pending.unread)
        try {
            store.interrupted()
            throw AssertionError("an unfinished write nobody can place was passed over")
        } catch (e: java.io.IOException) {
            assertEquals("The record of an unfinished write cannot be read right now", e.message)
        }
        assertEquals(1, store.unreadable())
        store.sweep()
        assertTrue(unread.isArmed)

        assertTrue(record.delete())
        record.writeBytes(bytes)
        assertEquals(listOf(readable.id, unread.id), store.interrupted().map { it.id })

        // Damaged for good, it says nothing and holds nobody up – it is kept and counted.
        record.writeText("kind=NO_SUCH_KIND\n")
        assertEquals(listOf(readable.id), store.interrupted().map { it.id })
        assertTrue(store.pending().unread.isEmpty())
        assertEquals(1, store.unreadable())
    }

    @Test
    fun `the record of a verified write that does not read holds nobody up`() {
        val store = BackupStore(dir)
        val entry = armed(store)
        store.commit(entry)
        val record = File(dir, "${entry.id}.meta")
        assertTrue(record.delete() && record.mkdir())

        assertTrue(store.interrupted().isEmpty())
        assertEquals(0, store.unreadable())
    }

    @Test
    fun `a folder that cannot be listed says nothing about what is in it`() {
        val store = BackupStore(dir)
        val entry = armed(store)
        assumeTrue(dir.setReadable(false))
        try {
            assumeTrue(dir.listFiles() == null) // not when the tests run as root

            for (ask in listOf<() -> Unit>({ store.interrupted() }, { store.pending() })) {
                try {
                    ask()
                    throw AssertionError("an unreadable folder was taken for an empty one")
                } catch (e: java.io.IOException) {
                    assertEquals("The folder of safety copies cannot be read", e.message)
                }
            }
            assertEquals(0, store.unreadable())
            store.sweep()
            store.commit(entry) // the mark goes down; the tidying up waits
        } finally {
            dir.setReadable(true)
        }
        assertTrue(entry.isArmed && entry.isCommitted)
    }

    @Test
    fun `where there is no folder yet there is nothing unfinished`() {
        val store = BackupStore(dir)

        assertTrue(store.interrupted().isEmpty())
        assertEquals(0, store.unreadable())
        store.sweep()
        assertFalse(dir.exists())
    }

    @Test
    fun `reopening a committed entry makes it an interrupted write again`() {
        val store = BackupStore(dir)
        val entry = armed(store)
        store.commit(entry)

        store.reopen(entry)

        assertEquals(entry.id, BackupStore(dir).interrupted().single().id)
    }

    // ---- an entry whose backup has gone missing --------------------------------------------------

    private fun parts(): List<String> = dir.list()!!.map { it.substringAfter('.') }.sorted()

    @Test
    fun `an entry that lost its backup is an unfinished write still, and a sweep leaves the rest of it`() {
        // Its file may be half-written, and what the write was to leave may be the only whole copy.
        val store = BackupStore(dir)
        val entry = sealed(store)
        assertTrue(entry.data.delete())

        assertEquals(entry.id, BackupStore(dir).interrupted().single().id)
        BackupStore(dir).sweep()

        assertEquals(listOf("meta", "new", "seal"), parts())
        assertArrayEquals(result, entry.result.readBytes())
        assertEquals(entry.id, BackupStore(dir).interrupted().single().id)
        // The backup is not vouched for, what is kept beside it is.
        assertEquals(false to true, BackupStore(dir).condition(entry).let { it.data to it.result })
    }

    @Test
    fun `what a missing backup means depends on the version of the app that made the entry`() {
        // This version never leaves an entry without a backup behind. The one before it deleted
        // the backup first when it removed an entry, and could be closed right after that.
        val store = BackupStore(dir)
        val entry = sealed(store)
        val record = File(dir, "${entry.id}.meta")
        val asRecorded = record.readText()
        fun readBack() = BackupStore(dir).interrupted().single()

        assertTrue(entry.lossIsCertain)
        assertTrue(readBack().lossIsCertain)
        for (format in listOf("format=2", "format=", "format=x", "")) {
            record.writeText(asRecorded.replace(Regex("format=\\d+"), format))
            assertFalse("a record that says \"$format\"", readBack().lossIsCertain)
            // That it says nothing of a loss makes it no entry without a seal: only the first version made those.
            assertEquals("a record that says \"$format\"", format.isEmpty(), readBack().isLegacy)
        }
        record.writeText(asRecorded.replace(Regex("format=\\d+"), "format=4"))
        assertTrue("later versions remove an entry as this one does", readBack().lossIsCertain)
    }

    @Test
    fun `a verified write that lost its backup is not unfinished, and is swept`() {
        val store = BackupStore(dir)
        val entry = sealed(store)
        store.commit(entry)
        assertTrue(entry.data.delete())

        assertTrue(BackupStore(dir).interrupted().isEmpty())
        BackupStore(dir).sweep()

        assertEquals(emptyList<String>(), dir.list()!!.toList())
    }

    @Test
    fun `an entry that lost its backup and its record is kept and counted, and holds nobody up`() {
        // Nobody can tell which file it was about. But what it was to leave there may be the only whole photo.
        val store = BackupStore(dir)
        val entry = sealed(store)
        assertTrue(entry.data.delete() && File(dir, "${entry.id}.meta").delete())

        assertTrue("it may be about any file, and will never say which", store.interrupted().isEmpty())
        assertEquals(1, store.unreadable())
        store.sweep()

        assertEquals(listOf("new", "seal"), parts())
        assertArrayEquals(result, entry.result.readBytes())
    }

    @Test
    fun `so is one that lost its seal as well, with its record and without`() {
        for (recordGone in listOf(false, true)) {
            dir.deleteRecursively()
            val store = BackupStore(dir)
            val entry = sealed(store)
            assertTrue(entry.data.delete() && File(dir, "${entry.id}.seal").delete())
            if (recordGone) assertTrue(File(dir, "${entry.id}.meta").delete())

            repeat(2) {
                // With its record it is an unfinished write that can be settled, without it one that is counted.
                assertEquals(if (recordGone) emptyList() else listOf(entry.id), BackupStore(dir).interrupted().map { it.id })
                assertEquals(if (recordGone) 1 else 0, BackupStore(dir).unreadable())
                BackupStore(dir).sweep()
            }

            assertEquals(if (recordGone) listOf("new") else listOf("meta", "new"), parts())
            assertArrayEquals(result, entry.result.readBytes())
            // Nothing vouches for it any more, so it is not taken for the photo the write was to leave.
            assertEquals(false to false, store.condition(entry).let { it.data to it.result })
        }
    }

    @Test
    fun `a write that never began is swept, however far it got`() {
        val store = BackupStore(dir)
        store.open("content://doc/1", "IMG_1.jpg", BackupStore.Kind.WHOLE_FILE)
        val staged = store.open("content://doc/2", "IMG_2.jpg", BackupStore.Kind.WHOLE_FILE)
        store.stage(staged) { it.write(backup) }
        val both = store.open("content://doc/3", "IMG_3.jpg", BackupStore.Kind.WHOLE_FILE)
        store.stage(both) { it.write(backup) }
        store.stageResult(both) { it.write(result) }

        assertTrue(store.interrupted().isEmpty())
        store.sweep()

        assertEquals(emptyList<String>(), dir.list()!!.toList())
    }

    @Test
    fun `what will not go of a removed entry is not taken for what is left of an unfinished write`() {
        // Also stands for a kill between two steps: the seal is gone, the rewritten file is not.
        for (lost in listOf(emptyList(), listOf("data"), listOf("data", "seal"))) {
            dir.deleteRecursively()
            val store = BackupStore(dir)
            val entry = sealed(store)
            for (part in lost) assertTrue(File(dir, "${entry.id}.$part").delete())
            assertTrue(entry.result.delete() && File(entry.result, "stuck").mkdirs())

            assertTrue(store.discard(entry))

            repeat(2) {
                assertEquals("lost before: $lost", listOf("new", "part"), parts())
                assertTrue(BackupStore(dir).interrupted().isEmpty())
                assertEquals(0, BackupStore(dir).unreadable())
                BackupStore(dir).sweep()
            }
            assertTrue(File(entry.result, "stuck").delete())
            BackupStore(dir).sweep()
            assertEquals(emptyList<String>(), dir.list()!!.toList())
        }
    }

    @Test
    fun `an entry that lost its backup is not removed when that cannot be put down`() {
        val store = BackupStore(dir)
        val entry = sealed(store)
        assertTrue(entry.data.delete())
        assertTrue(dir.setWritable(false))
        try {
            assertFalse(store.discard(entry))
        } finally {
            assertTrue(dir.setWritable(true))
        }

        assertEquals(listOf("meta", "new", "seal"), parts())
        assertEquals(entry.id, BackupStore(dir).interrupted().single().id)
    }

    @Test
    fun `a seal with nothing beside it is of no use, and is swept`() {
        // What a sweep of an earlier version could leave when the app was closed half-way through it.
        val store = BackupStore(dir)
        val entry = sealed(store)
        assertTrue(entry.data.delete() && entry.result.delete() && File(dir, "${entry.id}.meta").delete())

        assertEquals(0, store.unreadable())
        store.sweep()

        assertEquals(emptyList<String>(), dir.list()!!.toList())
    }

    @Test
    fun `an entry in quarantine stays when its backup and its record are gone`() {
        val store = BackupStore(dir)
        val entry = sealed(store)
        assertTrue(store.quarantine(entry))
        assertTrue(entry.data.delete() && File(dir, "${entry.id}.meta").delete())

        repeat(2) {
            assertEquals("it was given up, and said to be", 0, BackupStore(dir).unreadable())
            BackupStore(dir).sweep()
            assertEquals(listOf("held", "new", "seal"), parts())
        }
        assertArrayEquals(result, entry.result.readBytes())
    }

    @Test
    fun `without a record an entry on its way out is swept, and so is a verified one`() {
        val store = BackupStore(dir)
        val onItsWayOut = sealed(store)
        assertTrue(onItsWayOut.data.renameTo(File(dir, "${onItsWayOut.id}.part")) && File(dir, "${onItsWayOut.id}.meta").delete())
        val verified = sealed(store)
        store.commit(verified)
        assertTrue(verified.data.delete() && File(dir, "${verified.id}.meta").delete())

        assertEquals(0, store.unreadable())
        store.sweep()

        assertEquals(emptyList<String>(), dir.list()!!.toList())
    }

    @Test
    fun `an entry given up after it lost its backup is kept in quarantine like any other`() {
        val store = BackupStore(dir)
        val entry = sealed(store)
        assertTrue(entry.data.delete())

        assertTrue(store.quarantine(entry))
        BackupStore(dir).sweep()

        assertTrue(BackupStore(dir).interrupted().isEmpty())
        assertEquals(listOf("held", "meta", "new", "seal"), parts())
    }

    @Test
    fun `an entry that lost its backup can be discarded`() {
        val store = BackupStore(dir)
        val entry = sealed(store)
        assertTrue(entry.data.delete())

        assertTrue(store.discard(entry))

        assertEquals(emptyList<String>(), dir.list()!!.toList())
    }

    @Test
    fun `an entry that lost its backup is not removed while its seal will not go`() {
        // It has no backup to put beside the seal, which is all that tells an entry on its way
        // out from one that lost its backup. So it is still an unfinished write, and saying
        // that it was removed would let the next write to its file through.
        val store = BackupStore(dir)
        val entry = sealed(store)
        val seal = File(dir, "${entry.id}.seal")
        assertTrue(entry.data.delete())
        assertTrue(seal.delete() && File(seal, "stuck").mkdirs())

        assertFalse(store.discard(entry))

        assertEquals(listOf("meta", "new", "seal"), parts())
        assertEquals(entry.id, BackupStore(dir).interrupted().single().id)
        // Once the seal goes, so does the entry.
        assertTrue(File(seal, "stuck").delete())
        assertTrue(store.discard(entry))
        assertEquals(emptyList<String>(), dir.list()!!.toList())
    }

    @Test
    fun `a sweep leaves an entry on its way out as it is while its seal will not go`() {
        // What [discard] left: the backup under its staged name beside a seal that would not
        // go. Taking the rest away file by file could remove that backup before the record, and
        // a kill between the two would leave an entry that reads as one that lost its backup.
        val store = BackupStore(dir)
        val entry = sealed(store)
        val seal = File(dir, "${entry.id}.seal")
        val itsContent = seal.readBytes()
        assertTrue(seal.delete() && File(seal, "stuck").mkdirs())
        assertTrue(store.discard(entry))
        assertEquals(listOf("meta", "new", "part", "seal"), parts())

        BackupStore(dir).sweep()
        BackupStore(dir).sweep()

        assertEquals(listOf("meta", "new", "part", "seal"), parts())
        assertTrue(BackupStore(dir).interrupted().isEmpty())

        // The same for the undo copy of a verified write, which a sweep disarms itself.
        val verified = sealed(store).also { store.commit(it) }
        val itsSeal = File(dir, "${verified.id}.seal")
        assertTrue(itsSeal.delete() && File(itsSeal, "stuck").mkdirs())
        BackupStore(dir).sweep()
        BackupStore(dir).sweep()
        assertEquals(
            listOf("done", "meta", "new", "part", "seal"),
            dir.list()!!.filter { it.startsWith(verified.id) }.map { it.substringAfter('.') }.sorted(),
        )
        assertTrue(BackupStore(dir).interrupted().isEmpty())

        // With the seals able to go, everything does.
        assertTrue(File(seal, "stuck").delete() && seal.delete())
        seal.writeBytes(itsContent)
        assertTrue(File(itsSeal, "stuck").delete())
        BackupStore(dir).sweep()
        assertEquals(emptyList<String>(), dir.list()!!.toList())
    }

    @Test
    fun `an entry that was never armed is not one that lost its backup`() {
        // Killed between the two steps of arming: the seal is down, the backup still under its staged name.
        val store = BackupStore(dir)
        val entry = sealed(store)
        assertTrue(entry.data.renameTo(File(dir, "${entry.id}.part")))

        assertTrue(BackupStore(dir).interrupted().isEmpty())
        BackupStore(dir).sweep()

        assertEquals(emptyList<String>(), dir.list()!!.toList())
    }

    @Test
    fun `an entry on its way out is at no point one that lost its backup`() {
        // The app may be killed between any two steps of removing an entry. What is there then
        // must not read as a write whose file has to be settled: it was, before the entry went.
        val store = BackupStore(dir)
        val entry = sealed(store)
        val seal = File(dir, "${entry.id}.seal")
        val sealed = seal.readBytes()
        // Stands for a kill right after the seal was dealt with: it will not go, and the rest waits for it.
        assertTrue(seal.delete() && File(seal, "stuck").mkdirs())

        assertTrue("the entry is disarmed, and that is what was asked for", store.discard(entry))

        assertFalse("the backup is still armed", entry.isArmed)
        assertEquals(listOf("meta", "new", "part", "seal"), parts())
        assertArrayEquals("the backup was deleted outright", backup, File(dir, "${entry.id}.part").readBytes())
        assertTrue(BackupStore(dir).interrupted().isEmpty())

        // With the seal as it was the same files are those of an entry that was never armed.
        assertTrue(File(seal, "stuck").delete() && seal.delete())
        seal.writeBytes(sealed)
        assertTrue(BackupStore(dir).interrupted().isEmpty())
        BackupStore(dir).sweep()
        assertEquals(emptyList<String>(), dir.list()!!.toList())
    }

    @Test
    fun `a sweep takes what was cut short in the writing along with the entry`() {
        val store = BackupStore(dir)
        val entry = sealed(store)
        store.commit(entry)
        File(dir, "${entry.id}.seal.part").writeBytes(byteArrayOf(1))
        File(dir, "${entry.id}.meta.part").writeBytes(byteArrayOf(1))

        store.sweep()

        assertEquals(emptyList<String>(), dir.list()!!.toList())
    }

    @Test
    fun `discard removes every file of an entry`() {
        val store = BackupStore(dir)
        val entry = sealed(store)
        store.commit(entry)
        assertEquals(listOf("data", "done", "meta", "new", "seal"), dir.list()!!.map { it.substringAfter('.') }.sorted())

        assertTrue(store.discard(entry))

        assertEquals(emptyList<String>(), dir.list()!!.toList())
    }

    @Test
    fun `a complete backup whose record cannot be read is kept and counted`() {
        // Its file may be half-written, and this copy may be the only whole one.
        val store = BackupStore(dir)
        armed(store)
        File(dir, "0000000000000-broken.meta").writeText("kind=NO_SUCH_KIND\n")
        File(dir, "0000000000000-broken.data").writeBytes(byteArrayOf(9))
        File(dir, "0000000000001-norecord.data").writeBytes(byteArrayOf(8)) // the record is gone altogether

        assertEquals(1, store.interrupted().size)
        assertEquals(2, store.unreadable())
        store.sweep()

        assertEquals(
            listOf("0000000000000-broken.data", "0000000000000-broken.meta", "0000000000001-norecord.data"),
            dir.list()!!.filter { it.startsWith("000000000000") }.sorted(),
        )
        assertEquals(6, dir.list()!!.size) // and the record, the data and the seal of the one real entry
        assertArrayEquals(byteArrayOf(9), File(dir, "0000000000000-broken.data").readBytes())
    }

    @Test
    fun `a record that loads again makes its backup an interrupted write once more`() {
        val store = BackupStore(dir)
        val entry = armed(store)
        val record = File(dir, "${entry.id}.meta")
        val good = record.readBytes()
        record.writeText("kind=NO_SUCH_KIND\n") // could not be read at this start

        assertTrue(store.interrupted().isEmpty())
        store.sweep()
        record.writeBytes(good) // and can at the next

        assertEquals(entry.id, BackupStore(dir).interrupted().single().id)
        assertEquals(0, BackupStore(dir).unreadable())
    }

    @Test
    fun `what an unreadable record leaves behind without a complete backup is swept`() {
        val store = BackupStore(dir)
        File(dir.also { it.mkdirs() }, "0000000000000-opened.meta").writeText("kind=NO_SUCH_KIND\n")   // nothing was written yet
        File(dir, "0000000000001-staged.meta").writeText("kind=NO_SUCH_KIND\n")
        File(dir, "0000000000001-staged.part").writeBytes(byteArrayOf(9))                               // the backup was never finished
        File(dir, "0000000000002-undo.meta").writeText("kind=NO_SUCH_KIND\n")
        File(dir, "0000000000002-undo.data").writeBytes(byteArrayOf(9))
        File(dir, "0000000000002-undo.done").writeBytes(byteArrayOf())                                  // the write was verified

        assertEquals(0, store.unreadable())
        store.sweep()

        assertEquals(emptyList<String>(), dir.list()!!.toList())
    }
}
