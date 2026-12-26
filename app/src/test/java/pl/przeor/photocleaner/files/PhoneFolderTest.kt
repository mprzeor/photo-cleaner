package pl.przeor.photocleaner.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.CancellationException

class PhoneFolderTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val storage = File("/storage/emulated/0")

    private fun file(path: String) = File(temp.root, path).apply {
        parentFile!!.mkdirs()
        writeText(path)
    }

    @Test
    fun `a picked folder is found by its place in the storage`() {
        assertEquals(File("/storage/emulated/0/DCIM/2026.12 Dubai"), PhoneFolder.at("primary:DCIM/2026.12 Dubai", storage))
        assertEquals(File("/storage/emulated/0"), PhoneFolder.at("primary:", storage))
        assertEquals(File("/storage/emulated/0/Documents/Scans"), PhoneFolder.at("home:Scans", storage))
        assertNull("a memory stick", PhoneFolder.at("1A2B-3C4D:DCIM", storage))
    }

    @Test
    fun `a folder is called by its place in the storage`() {
        assertEquals("Internal storage/DCIM/2026.12 Dubai", PhoneFolder.label(File(storage, "DCIM/2026.12 Dubai"), storage))
        assertEquals("Internal storage", PhoneFolder.label(storage, storage))
    }

    @Test
    fun `the files of a folder and of its subfolders are listed`() {
        for (path in listOf("b.jpg", "a.jpg", "Trip/t.mp4", "Trip/Day 1/d.jpg", "Empty/x")) file(path)
        File(temp.root, "Empty/x").delete()

        val listing = PhoneFolder.list(temp.root)

        assertEquals(listOf("a.jpg", "b.jpg", "Trip/t.mp4", "Trip/Day 1/d.jpg"), listing.files.map { it.path })
        assertEquals(listOf("", "", "Trip", "Trip/Day 1"), listing.files.map { it.folder })
        assertEquals(3, listing.subfolders)
        assertEquals(0, listing.unreadable)
    }

    @Test
    fun `without subfolders only the folder itself is listed`() {
        for (path in listOf("a.jpg", "Trip/t.mp4")) file(path)

        assertEquals(listOf("a.jpg"), PhoneFolder.list(temp.root, subfolders = false).files.map { it.path })
    }

    @Test
    fun `hidden folders and photos in the Trash are left out`() {
        for (path in listOf("a.jpg", ".trashed-1700000000-old.jpg", ".thumbnails/1.jpg", "Trip/.trashed-1700000000-t.jpg")) file(path)

        assertEquals(listOf("a.jpg"), PhoneFolder.list(temp.root).files.map { it.path })
    }

    @Test
    fun `a subfolder that cannot be read is counted and the rest is listed`() {
        for (path in listOf("Locked/l.jpg", "Open/o.jpg")) file(path)
        val locked = File(temp.root, "Locked")
        assertTrue(locked.setReadable(false))
        try {
            val listing = PhoneFolder.list(temp.root)

            assertEquals(listOf("Open/o.jpg"), listing.files.map { it.path })
            assertEquals(1, listing.unreadable)
        } finally {
            locked.setReadable(true)
        }
    }

    @Test
    fun `a folder that is not there is a failure, not an empty folder`() {
        assertThrows(IOException::class.java) { PhoneFolder.list(File(temp.root, "gone")) }
    }

    @Test
    fun `the listing can be stopped before every folder`() {
        file("Trip/t.mp4")
        var asked = 0

        assertThrows(CancellationException::class.java) {
            PhoneFolder.list(temp.root) { if (++asked == 2) throw CancellationException("stop") }
        }
    }

    @Test
    fun `a renamed file is the same file under the new name`() {
        val renamed = PhoneFolder.rename(file("IMG_1.jpg"), "20260131_142530.jpg")

        assertEquals(File(temp.root, "20260131_142530.jpg"), renamed)
        assertEquals("IMG_1.jpg", renamed.readText())
        assertEquals(listOf("20260131_142530.jpg"), temp.root.list()!!.toList())
    }

    @Test
    fun `a file whose new name is taken is left as it is, and so is the other one`() {
        val photo = file("IMG_1.jpg")
        val other = file("20260131_142530.jpg")

        assertThrows(PhoneFolder.NameTakenException::class.java) { PhoneFolder.rename(photo, other.name) }
        assertEquals("IMG_1.jpg", photo.readText())
        assertEquals("20260131_142530.jpg", other.readText())
    }
}
