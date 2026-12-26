package pl.przeor.photocleaner.analysis

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class EditedPhotoTest {
    @get:Rule
    val storage = TemporaryFolder()

    private fun file(path: String) = File(storage.root, path).apply {
        parentFile!!.mkdirs()
        createNewFile()
    }

    private fun withoutOriginal(vararg photos: File) = EditedPhoto.withoutOriginal(photos.toList())

    @Test
    fun `a photo with _lr in its name is edited`() {
        assertTrue(EditedPhoto.isEdited("20260131_142530_lr.jpg"))
        assertTrue(EditedPhoto.isEdited("20260131_142530_LR(1).jpg"))
        assertFalse(EditedPhoto.isEdited("20260131_142530.jpg"))
    }

    @Test
    fun `its original is the photo of the same name without _lr in _raw, whatever the extension`() {
        val fromDng = file("Camera/a_lr.jpg")
        val fromJpg = file("Camera/b_LR(1).jpg")
        file("Camera/_raw/a.dng")
        file("Camera/_raw/B.JPG")

        assertEquals(emptySet<File>(), withoutOriginal(fromDng, fromJpg))
    }

    @Test
    fun `an original next to the photo, in another folder's _raw, in the Trash or only an edited one does not count`() {
        val besides = file("Camera/a_lr.jpg")
        val elsewhere = file("Camera/b_lr.jpg")
        val trashed = file("Camera/c_lr.jpg")
        val edited = file("Camera/d_lr.jpg")
        file("Camera/a.jpg")
        file("Trip/_raw/b.dng")
        file("Camera/_raw/.trashed-1800000000-c.dng")
        file("Camera/_raw/d_lr.dng")

        assertEquals(setOf(besides, elsewhere, trashed, edited), withoutOriginal(besides, elsewhere, trashed, edited))
    }

    @Test
    fun `nothing is said of a photo that is not edited`() {
        assertEquals(emptySet<File>(), withoutOriginal(file("Camera/a.jpg")))
    }

    @Test
    fun `an edited photo is not counted as space to free`() {
        val group = DuplicateGroup(listOf(photo("best.jpg", size = 5), photo("a_lr.jpg", size = 4), photo("copy.jpg", size = 3)))

        assertEquals(3, group.reclaimableBytes)
    }
}
