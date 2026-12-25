package pl.przeor.photocleaner.timeline.io

import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class RenameTest {
    /** The names in a folder of the phone's storage, which finds a free name rather than overwrite a file. */
    private val folder = mutableSetOf("IMG_1.jpg")

    private fun give(document: Uri, name: String): SafOps.ChildDoc {
        folder -= document.toString().substringAfterLast('/')
        val free = if (name in folder) name.replace(".jpg", " (1).jpg") else name
        folder += free
        return SafOps.ChildDoc(Uri.parse("content://docs/$free"), free, free, "image/jpeg", 1, 1)
    }

    private fun rename() = SafOps.renameExactly(Uri.parse("content://docs/IMG_1.jpg"), "IMG_1.jpg", "20260131_142530.jpg", ::give)

    @Test
    fun `a file gets the new name and the address that goes with it`() {
        assertEquals("content://docs/20260131_142530.jpg", rename().uri.toString())
        assertEquals(setOf("20260131_142530.jpg"), folder)
    }

    @Test
    fun `a file whose new name is taken keeps the one it had`() {
        folder += "20260131_142530.jpg"

        assertThrows(SafOps.NameTakenException::class.java) { rename() }
        assertEquals(setOf("IMG_1.jpg", "20260131_142530.jpg"), folder)
    }
}
