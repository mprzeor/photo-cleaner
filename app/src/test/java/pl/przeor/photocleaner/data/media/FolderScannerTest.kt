package pl.przeor.photocleaner.data.media

import android.provider.DocumentsContract
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import pl.przeor.photocleaner.data.media.FolderScanner.Child
import java.io.IOException
import java.util.concurrent.CancellationException

/** The rules of the duplicate scan's walk over the picked folder ([FolderScanner.walk]). */
class FolderScannerTest {
    private fun dir(id: String, name: String = id) = Child(id, name, DocumentsContract.Document.MIME_TYPE_DIR)

    private fun file(name: String, mime: String = "image/jpeg") = Child(name, name, mime)

    /** A folder tree by document id. A folder that is not in it cannot be listed. */
    private class Tree(private val folders: Map<String, List<Child>>) {
        val listed = ArrayList<String>()
        var checks = 0

        fun walk(recursive: Boolean = true, checkActive: () -> Unit = {}) = FolderScanner.walk(
            rootId = "root",
            recursive = recursive,
            checkActive = {
                checks++
                checkActive()
            },
            children = { id ->
                listed += id
                folders[id] ?: throw IOException("denied: $id")
            },
        )
    }

    private fun names(walked: FolderScanner.Walked) = walked.images.map { it.name }

    private val trip = mapOf(
        "root" to listOf(file("a.jpg"), dir("A"), dir("B"), file("b.png", "image/png")),
        "A" to listOf(file("a1.jpg")),
        "B" to listOf(file("b1.jpg"), dir("C")),
        "C" to listOf(file("c1.webp", "image/webp")),
    )

    @Test
    fun `the images of the picked folder and of every subfolder are listed`() {
        val tree = Tree(trip)
        val walked = tree.walk()

        // The picked folder first, then its subfolders, the last one first and each to its depth:
        // the order decides which of two equal photos a group shows first, so it stays as it was.
        assertEquals(listOf("a.jpg", "b.png", "b1.jpg", "c1.webp", "a1.jpg"), names(walked))
        assertEquals(listOf("root", "B", "C", "A"), tree.listed)
        assertEquals(0, walked.unreadableFolders)
    }

    @Test
    fun `without subfolders only the picked folder is listed`() {
        val tree = Tree(trip)
        val walked = tree.walk(recursive = false)

        assertEquals(listOf("a.jpg", "b.png"), names(walked))
        assertEquals(listOf("root"), tree.listed)
        assertEquals(0, walked.unreadableFolders)
    }

    @Test
    fun `hidden folders, hidden files and what is not an image are left out`() {
        val tree = Tree(
            mapOf(
                "root" to listOf(
                    dir(".thumbnails"),
                    file(".trashed-1700000000-old.jpg"), // the system Trash keeps a photo in place under such a name
                    file("clip.mp4", "video/mp4"),
                    file("notes.txt", "text/plain"),
                    file("unknown.jpg", ""), // the provider names no type
                    file("kept.jpg"),
                ),
                ".thumbnails" to listOf(file("thumb.jpg")),
            ),
        )
        val walked = tree.walk()

        assertEquals(listOf("kept.jpg"), names(walked))
        assertEquals("a hidden folder is not even asked for", listOf("root"), tree.listed)
        assertEquals(0, walked.unreadableFolders)
    }

    @Test
    fun `a subfolder that cannot be listed is counted and the rest is still scanned`() {
        val tree = Tree(
            mapOf(
                "root" to listOf(file("a.jpg"), dir("first"), dir("locked"), dir("offline"), dir("last")),
                "first" to listOf(file("f.jpg")),
                "last" to listOf(file("l.jpg"), dir("deeper")),
                // "locked", "offline" and "deeper" cannot be listed
            ),
        )
        val walked = tree.walk()

        assertEquals(listOf("a.jpg", "l.jpg", "f.jpg"), names(walked))
        assertEquals("every folder was tried", listOf("root", "last", "deeper", "offline", "locked", "first"), tree.listed)
        assertEquals(3, walked.unreadableFolders)
    }

    @Test
    fun `a picked folder that cannot be listed fails the scan`() {
        // An empty result would say "no photos here" about a folder nobody has seen.
        val tree = Tree(emptyMap())
        try {
            tree.walk()
            fail("the scan went on without the picked folder")
        } catch (e: IOException) {
            assertEquals("denied: root", e.message)
        }
        assertEquals(listOf("root"), tree.listed)
    }

    @Test
    fun `the scan is asked whether to go on before every folder`() {
        val tree = Tree(trip)
        tree.walk()
        assertEquals(4, tree.checks)

        // Cancelled before the picked folder is asked for: nothing is listed at all.
        val untouched = Tree(trip)
        assertCancelled { untouched.walk(checkActive = { throw CancellationException("cancelled") }) }
        assertEquals(emptyList<String>(), untouched.listed)

        // Cancelled once the picked folder has been listed: no subfolder is asked for.
        val stopped = Tree(trip)
        assertCancelled { stopped.walk(checkActive = { if (stopped.listed.isNotEmpty()) throw CancellationException("cancelled") }) }
        assertEquals(listOf("root"), stopped.listed)
    }

    @Test
    fun `a scan cancelled while a subfolder is listed stops instead of counting it as unreadable`() {
        var listed = 0
        try {
            FolderScanner.walk("root", recursive = true, checkActive = {}) { id ->
                listed++
                when (id) {
                    "root" -> listOf(dir("A"), dir("B"))
                    else -> throw CancellationException("cancelled") // as the wait for a loading folder does
                }
            }
            fail("the scan went on after it was cancelled")
        } catch (e: CancellationException) {
            assertEquals("cancelled", e.message)
        }
        assertEquals("no folder was asked for after the cancellation", 2, listed)
    }

    private fun assertCancelled(walk: () -> Unit) {
        try {
            walk()
            fail("the scan went on after it was cancelled")
        } catch (e: CancellationException) {
            assertEquals("cancelled", e.message)
        }
    }
}
