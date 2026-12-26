package pl.przeor.photocleaner.files

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class SafeWriterTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val shot = 1_714_557_600_000L // 2024-05-01T10:00:00Z
    private val moved = shot + 86_400_000L
    private val before = ByteArray(3_000_000) { (it * 7 % 251).toByte() }

    private val folder: File by lazy { temp.newFolder("Camera") }
    private val originals: File by lazy { File(temp.root, "undo") }
    private val finished = ArrayList<Pair<File, Long>>()
    private var whileFinishing: (File) -> Unit = {}
    private val writer: SafeWriter by lazy {
        SafeWriter(originals) { file, modified ->
            finished += file to modified
            whileFinishing(file)
            FileTimes.Result.UPDATED
        }
    }

    private fun photo(name: String = "IMG_1.jpg", bytes: ByteArray = before): File =
        File(folder, name).also { it.writeBytes(bytes); it.setLastModified(shot) }

    /** What is kept for an undo. */
    private fun kept(): List<File> = originals.listFiles().orEmpty().toList()

    /** What the tests write: two bytes in the middle, and one more at the end. */
    private fun change(copy: File) {
        val bytes = copy.readBytes()
        bytes[1_000]++
        bytes[1_001]++
        copy.writeBytes(bytes + 1)
    }

    private fun assertUntouched(file: File) {
        assertArrayEquals(before, file.readBytes())
        assertEquals(shot, file.lastModified())
    }

    @Test
    fun `the changed copy takes the place of the file`() {
        val file = photo()

        val written = writer.write(file, moved, ::change)

        assertEquals(before.size + 1L, file.length())
        assertEquals((before[1_000] + 1).toByte(), file.readBytes()[1_000])
        assertEquals(moved, file.lastModified())
        assertEquals(listOf(file to moved), finished)
        assertEquals(FileTimes.Result.UPDATED, written.fileTime)
        assertEquals("nothing else is left in the folder", listOf(file), folder.listFiles()!!.toList())
    }

    @Test
    fun `without another time the file keeps the one it had`() {
        val file = photo()

        writer.write(file, change = ::change)

        assertEquals(shot, file.lastModified())
        assertEquals(listOf(file to shot), finished)
    }

    @Test
    fun `until the copy takes its place the file is what it was`() {
        // Wherever the app is closed meanwhile, this is what is left under the name of the file.
        val file = photo()

        writer.write(file, moved) { copy ->
            change(copy)
            assertUntouched(file)
            assertTrue("scans leave the copy out", copy.name.startsWith("."))
        }
    }

    @Test
    fun `a write that fails changes nothing and leaves nothing behind`() {
        val file = photo()

        val failure = assertThrows(IOException::class.java) {
            writer.write(file, moved) { copy ->
                change(copy)
                throw IOException("does not read back")
            }
        }

        assertEquals("does not read back", failure.message)
        assertUntouched(file)
        assertEquals(listOf(file), folder.listFiles()!!.toList())
        assertTrue(kept().isEmpty())
        assertTrue(finished.isEmpty())
    }

    @Test
    fun `after a write that fails the one before it can still be taken back`() {
        val file = photo()
        val written = writer.write(file, moved, ::change)
        val other = photo("IMG_2.jpg")

        assertThrows(IOException::class.java) { writer.write(other, moved) { throw IOException("no field for a date") } }

        assertTrue(writer.canUndo(written))
        writer.undo(written)
        assertUntouched(file)
        assertUntouched(other)
        assertTrue(kept().isEmpty())
    }

    @Test
    fun `what somebody else writes to the file meanwhile stays`() {
        val file = photo()

        assertThrows(FileChangedException::class.java) {
            writer.write(file, moved) { copy ->
                change(copy)
                file.writeText("edited in Gallery")
            }
        }

        assertEquals("edited in Gallery", file.readText())
    }

    @Test
    fun `a file that is gone is not made anew`() {
        val gone = File(folder, "gone.jpg")

        assertThrows(IOException::class.java) { writer.write(gone, moved) {} }

        assertFalse(gone.exists())
        assertTrue(folder.listFiles()!!.isEmpty())
    }

    @Test
    fun `a copy left behind when the app was closed is in nobody's way`() {
        val file = photo()
        File(folder, SafeWriter.COPY).writeBytes(ByteArray(9_000_000))

        writer.write(file, moved, ::change)

        assertEquals(before.size + 1L, file.length())
        assertEquals(listOf(file), folder.listFiles()!!.toList())
    }

    @Test
    fun `an undo puts the file back byte for byte, with its time`() {
        val file = photo()
        val written = writer.write(file, moved, ::change)
        assertTrue(writer.canUndo(written))

        assertEquals(FileTimes.Result.UPDATED, writer.undo(written))

        assertUntouched(file)
        assertEquals(file to shot, finished.last())
        assertFalse(writer.canUndo(written))
        assertTrue(kept().isEmpty())
        assertEquals(listOf(file), folder.listFiles()!!.toList())
    }

    @Test
    fun `an undo is refused once somebody else has written to the file`() {
        for (edit in listOf<(File) -> Unit>({ it.appendText("!") }, { it.setLastModified(moved + 60_000L) })) {
            val file = photo()
            val written = writer.write(file, moved, ::change)
            edit(file)
            val edited = file.readBytes()

            assertThrows(FileChangedException::class.java) { writer.undo(written) }

            assertArrayEquals(edited, file.readBytes())
            assertFalse("and is not offered again", writer.canUndo(written))
        }
    }

    @Test
    fun `what somebody else writes while the media library reads the file is not undone`() {
        // The second one leaves the size as it is.
        for (edit in listOf<(File) -> Unit>({ it.appendText("!") }, { it.setLastModified(moved + 60_000L) })) {
            val file = photo()
            whileFinishing = edit
            val written = writer.write(file, moved, ::change)
            val edited = file.readBytes()

            assertThrows(FileChangedException::class.java) { writer.undo(written) }

            assertArrayEquals(edited, file.readBytes())
        }
    }

    @Test
    fun `an undo the storage did not take can be tried again`() {
        val file = photo()
        val written = writer.write(file, moved, ::change)
        assumeTrue(folder.setWritable(false) && !folder.canWrite())
        try {
            assertThrows(IOException::class.java) { writer.undo(written) }
        } finally {
            folder.setWritable(true)
        }

        assertTrue(writer.canUndo(written))
        writer.undo(written)
        assertUntouched(file)
    }

    @Test
    fun `only the last write can be undone, whichever function made it`() {
        val file = photo()
        val byTimeline = writer.write(file, moved, ::change)
        val byGeo = writer.write(file, change = ::change)
        val left = file.readBytes()

        assertThrows(IOException::class.java) { writer.undo(byTimeline) }
        assertEquals("the original of the first write is gone", 1, kept().size)

        assertArrayEquals(left, file.readBytes())
        writer.undo(byGeo)
        assertEquals(before.size + 1L, file.length())
        assertEquals(moved, file.lastModified())
    }

    @Test
    fun `a write that is not going to be undone lets go of the original`() {
        val file = photo()
        val first = writer.write(file, moved, ::change)
        val second = writer.write(file, moved, ::change)

        writer.forget(first)
        assertTrue("that was not the last one", writer.canUndo(second))

        writer.forget(second)
        assertFalse(writer.canUndo(second))
        assertTrue(kept().isEmpty())
    }

    @Test
    fun `what an earlier run kept for an undo is cleared`() {
        originals.mkdirs()
        File(originals, "1.orig").writeBytes(before)

        assertTrue(writer.run { kept().isEmpty() })
    }
}
