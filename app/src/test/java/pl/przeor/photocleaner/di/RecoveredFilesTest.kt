package pl.przeor.photocleaner.di

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RecoveredFilesTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val dir: File by lazy { File(temp.root, "recovered") }

    private fun copy(content: String): File = temp.newFile().also { it.writeText(content) }

    @Test
    fun `the copy is kept under the name of the file it was for`() {
        val source = copy("the photo")

        val kept = RecoveredFiles.keep(dir, "IMG_1.jpg", source)

        assertEquals(File(dir, "IMG_1.jpg"), kept)
        assertEquals("the photo", kept!!.readText())
        assertEquals("the copy handed over stays where it was", "the photo", source.readText())
    }

    @Test
    fun `a copy already there under that name is not overwritten`() {
        val first = RecoveredFiles.keep(dir, "IMG_1.jpg", copy("of the first save"))
        val second = RecoveredFiles.keep(dir, "IMG_1.jpg", copy("of the second save"))
        val third = RecoveredFiles.keep(dir, "IMG_1.jpg", copy("of the third save"))

        assertEquals(listOf("IMG_1.jpg", "1_IMG_1.jpg", "2_IMG_1.jpg"), listOf(first, second, third).map { it!!.name })
        assertEquals("of the first save", first!!.readText())
        assertEquals("of the third save", third!!.readText())
    }

    @Test
    fun `a name that would lead out of the folder, or is empty, is made into a plain file name`() {
        assertEquals(File(dir, ".._.._DCIM_IMG_1.jpg"), RecoveredFiles.keep(dir, "../../DCIM/IMG_1.jpg", copy("a")))
        assertEquals(File(dir, "photo"), RecoveredFiles.keep(dir, "  ", copy("b")))
    }

    @Test
    fun `a photo goes to the pictures, a video to the movies and anything else to the downloads`() {
        assertEquals(RecoveredFiles.Shelf.PICTURES to "image/jpeg", RecoveredFiles.shelfFor("IMG_1.JPG"))
        assertEquals(RecoveredFiles.Shelf.PICTURES to "image/heic", RecoveredFiles.shelfFor("rewritten_IMG_2.heic"))
        assertEquals(RecoveredFiles.Shelf.MOVIES to "video/mp4", RecoveredFiles.shelfFor("VID_1.mp4"))
        assertEquals(RecoveredFiles.Shelf.MOVIES to "video/quicktime", RecoveredFiles.shelfFor("clip.mov"))
        // A raw photo has no type the collection of pictures takes, and a copy whose record is damaged has no name to go by.
        assertEquals(RecoveredFiles.Shelf.DOWNLOADS to "application/octet-stream", RecoveredFiles.shelfFor("IMG_3.cr2"))
        assertEquals(RecoveredFiles.Shelf.DOWNLOADS to "application/octet-stream", RecoveredFiles.shelfFor("unfinished-save-0000000000001"))
    }

    @Test
    fun `the folders are the ones the gallery and the file managers show`() {
        assertEquals(listOf("Pictures", "Movies", "Download"), RecoveredFiles.Shelf.values().map { it.folder })
        assertEquals("PhotoCleaner recovered", RecoveredFiles.ALBUM)
        assertEquals(".._IMG_1.jpg", RecoveredFiles.plainName("../IMG_1.jpg"))
        assertEquals("photo", RecoveredFiles.plainName(" "))
    }

    @Test
    fun `a copy counts as visible only when the media store changed its row and the row does not say otherwise`() {
        assertTrue(RecoveredFiles.isPublished(rowsUpdated = 1, stillPending = false))
        // The update went through and the row does not answer the question afterwards: taken at its word.
        assertTrue(RecoveredFiles.isPublished(rowsUpdated = 1, stillPending = null))

        // No row changed, without any failure: the copy is still hidden, or already gone.
        assertFalse(RecoveredFiles.isPublished(rowsUpdated = 0, stillPending = false))
        assertFalse(RecoveredFiles.isPublished(rowsUpdated = 0, stillPending = null))
        assertFalse(RecoveredFiles.isPublished(rowsUpdated = 1, stillPending = true))
    }

    @Test
    fun `when the copy cannot be made there is no result and nothing half-made`() {
        val notAFolder = temp.newFile("recovered-is-a-file")

        assertNull(RecoveredFiles.keep(notAFolder, "IMG_1.jpg", copy("the photo")))

        assertArrayEquals(ByteArray(0), notAFolder.readBytes())
    }

    // ---- copies that had to stay in the app's own folder ----------------------------------------

    private fun kept(vararg names: String): List<File> {
        dir.mkdirs()
        return names.map { name -> File(dir, name).also { it.writeText("copy of $name") } }
    }

    @Test
    fun `what waits in the folder is its files, in the order of their names`() {
        kept("b.jpg", "a.mp4", "1_a.mp4")
        File(dir, "a folder").mkdir()

        assertEquals(listOf("1_a.mp4", "a.mp4", "b.jpg"), RecoveredFiles.waitingIn(dir).map { it.name })
        assertEquals(emptyList<File>(), RecoveredFiles.waitingIn(File(temp.root, "never made")))
    }

    @Test
    fun `a copy leaves the folder only once it is whole somewhere else`() {
        val files = kept("a.jpg", "b.jpg", "c.jpg")
        val offered = ArrayList<String>()

        val left = RecoveredFiles.moveEach(files) { file ->
            offered += file.name
            when (file.name) {
                "a.jpg" -> true
                "b.jpg" -> false                               // it did not read back as it was written
                else -> throw IllegalStateException("the folder that was picked is gone")
            }
        }

        assertEquals(listOf("a.jpg", "b.jpg", "c.jpg"), offered)
        assertEquals(2, left)
        assertEquals(listOf("b.jpg", "c.jpg"), RecoveredFiles.waitingIn(dir).map { it.name })
        assertEquals("copy of b.jpg", File(dir, "b.jpg").readText())
    }

    @Test
    fun `when every copy got out nothing stays`() {
        assertEquals(0, RecoveredFiles.moveEach(kept("a.jpg", "b.mp4")) { true })
        assertEquals(emptyList<File>(), RecoveredFiles.waitingIn(dir))
        assertEquals(0, RecoveredFiles.moveEach(emptyList()) { throw AssertionError("nothing to move") })
    }

    @Test
    fun `a copy that got out but cannot be removed here still counts as waiting`() {
        val files = kept("a.jpg")
        org.junit.Assume.assumeTrue(dir.setWritable(false) && !dir.canWrite())
        try {
            assertEquals(1, RecoveredFiles.moveEach(files) { true })
        } finally {
            dir.setWritable(true)
        }
        assertTrue(File(dir, "a.jpg").exists())
    }
}
