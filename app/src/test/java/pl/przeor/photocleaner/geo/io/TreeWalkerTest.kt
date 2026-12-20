package pl.przeor.photocleaner.geo.io

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CancellationException

class TreeWalkerTest {

    /** A file is its own document unless it is given an [id]; a folder is identified by its name unless told otherwise. */
    private class Node(val name: String, val children: List<Node>? = null, val unreadable: Boolean = false, val id: Any = if (children == null) Any() else name) {
        val isFolder get() = children != null
    }

    private fun dir(name: String, vararg children: Node, unreadable: Boolean = false, id: String = name) =
        Node(name, children.toList(), unreadable, id)

    private fun file(name: String) = Node(name)

    private fun file(name: String, id: String) = Node(name, id = id)

    private fun walk(root: Node, onFolder: () -> Unit = {}) = TreeWalker.walk(
        root = root,
        children = { if (it.unreadable) throw IOException("denied") else it.children!! },
        isFolder = { it.isFolder },
        name = { it.name },
        key = { it.id },
        onFolder = onFolder,
    )

    private fun paths(listing: TreeWalker.Listing<Node>) = listing.files.map { found -> found.path { it.name } }

    @Test
    fun `a flat folder lists its files with an empty folder path`() {
        val listing = walk(dir("root", file("a.jpg"), file("b.mp4")))
        assertEquals(listOf("a.jpg", "b.mp4"), paths(listing))
        assertTrue(listing.files.all { it.folder.isEmpty() })
        assertEquals(0, listing.subfolders)
        assertEquals(0, listing.unreadable)
    }

    @Test
    fun `files of every subfolder are listed with their relative folder`() {
        val root = dir(
            "root",
            file("top.jpg"),
            dir("Trip", file("t1.jpg"), dir("Day 1", file("d1.jpg"), dir("raw", file("r1.dng")))),
            dir("Other", file("o1.jpg")),
        )
        val listing = walk(root)
        // Breadth-first: the picked folder first, then one level at a time.
        assertEquals(listOf("top.jpg", "Trip/t1.jpg", "Other/o1.jpg", "Trip/Day 1/d1.jpg", "Trip/Day 1/raw/r1.dng"), paths(listing))
        assertEquals(listOf("", "Trip", "Other", "Trip/Day 1", "Trip/Day 1/raw"), listing.files.map { it.folder })
        assertEquals(4, listing.subfolders)
    }

    @Test
    fun `hidden folders are not entered, hidden files are left to the caller`() {
        val root = dir(
            "root",
            file(".trashed-1-a.jpg"),
            dir(".thumbnails", file("thumb.jpg"), dir("deep", file("x.jpg"))),
            dir("Visible", file("v.jpg")),
        )
        val listing = walk(root)
        assertEquals(listOf(".trashed-1-a.jpg", "Visible/v.jpg"), paths(listing))
        assertEquals(1, listing.subfolders)
        assertTrue(TreeWalker.isHidden(".thumbnails"))
        assertTrue(TreeWalker.isHidden(""))
        assertFalse(TreeWalker.isHidden("DCIM"))
    }

    @Test
    fun `an unreadable subfolder is skipped and counted`() {
        val root = dir("root", file("a.jpg"), dir("Locked", file("l.jpg"), unreadable = true), dir("Open", file("o.jpg")))
        val listing = walk(root)
        assertEquals(listOf("a.jpg", "Open/o.jpg"), paths(listing))
        assertEquals(1, listing.subfolders)
        assertEquals(1, listing.unreadable)
    }

    @Test
    fun `an unreadable root fails the walk`() {
        assertThrows(IOException::class.java) { walk(dir("root", file("a.jpg"), unreadable = true)) }
    }

    @Test
    fun `a folder reachable twice is listed once`() {
        val shared = dir("Shared", file("s.jpg"), id = "id-shared")
        val alias = dir("Alias", file("s.jpg"), id = "id-shared")
        val loop = dir("Loop", dir("root-again", file("never.jpg"), id = "id-root"))
        val listing = walk(dir("root", shared, alias, loop, id = "id-root"))
        assertEquals(listOf("Shared/s.jpg"), paths(listing))
        assertEquals(2, listing.subfolders) // Shared and Loop; Alias and the link back to the root are not entered
    }

    @Test
    fun `a file shown in two folders is listed once, where it was met first`() {
        // A provider may show one document under several parents (a shared album, say).
        val root = dir(
            "root",
            dir("Album", file("IMG_1.jpg", id = "doc-1"), file("only-here.jpg")),
            dir("Camera", file("IMG_1.jpg", id = "doc-1"), file("IMG_2.jpg", id = "doc-2")),
            file("IMG_2.jpg", id = "doc-2"),
        )
        val listing = walk(root)
        assertEquals(listOf("IMG_2.jpg", "Album/IMG_1.jpg", "Album/only-here.jpg"), paths(listing))
    }

    @Test
    fun `files that only share a name are different files`() {
        val listing = walk(dir("root", dir("A", file("IMG_1.jpg")), dir("B", file("IMG_1.jpg"))))
        assertEquals(listOf("A/IMG_1.jpg", "B/IMG_1.jpg"), paths(listing))
    }

    @Test
    fun `the folder callback runs once per listed folder and can cancel the walk`() {
        val root = dir("root", dir("A", dir("B", file("b.jpg"))), dir("C"))
        var calls = 0
        walk(root) { calls++ }
        assertEquals(4, calls) // root, A, C, B

        var seen = 0
        assertThrows(CancellationException::class.java) {
            walk(root) { if (++seen == 2) throw CancellationException("stop") }
        }
    }
}
