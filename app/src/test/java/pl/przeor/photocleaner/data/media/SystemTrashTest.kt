package pl.przeor.photocleaner.data.media

import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class SystemTrashTest {
    private val root = "/storage/emulated/0"

    /** An image as the folder scan lists it, under the document id the storage provider gives it. */
    private fun image(documentId: String) = ImageEntry(
        key = "com.android.externalstorage.documents|$documentId",
        uri = Uri.parse("content://com.android.externalstorage.documents/document/$documentId"),
        name = documentId.substringAfterLast('/'),
        size = 1L,
        lastModified = 1L,
        mimeType = "image/jpeg",
    )

    private fun kept(images: List<ImageEntry>, trashedPaths: Set<String>, primaryRoot: String? = root): List<String> =
        SystemTrash.withoutTrashed(images, trashedPaths, primaryRoot).map { it.key.substringAfter('|') }

    @Test
    fun aPhotoWithTheNameOneInTheTrashHadIsStillScanned() {
        // IMG_1.jpg was moved to the Trash, where it is kept under another name, and a file called
        // IMG_1.jpg was put into the folder again: copied back, or restored from a backup.
        val trashed = setOf("$root/DCIM/Camera/.trashed-1767225600-IMG_1.jpg")
        val listed = listOf(image("primary:DCIM/Camera/IMG_1.jpg"), image("primary:DCIM/Camera/IMG_2.jpg"))

        assertEquals(listOf("primary:DCIM/Camera/IMG_1.jpg", "primary:DCIM/Camera/IMG_2.jpg"), kept(listed, trashed))
    }

    @Test
    fun aFileThatIsInTheTrashIsLeftOutUnderWhateverNameItIsListed() {
        val trashed = setOf(
            "$root/DCIM/Camera/trashed-1767225600-IMG_1.jpg",
            "/storage/1A2B-3C4D/DCIM/.trashed-1767225600-IMG_9.jpg",
        )
        val listed = listOf(
            image("primary:DCIM/Camera/trashed-1767225600-IMG_1.jpg"),
            image("primary:DCIM/Camera/IMG_2.jpg"),
            image("1A2B-3C4D:DCIM/.trashed-1767225600-IMG_9.jpg"), // on a memory card
            image("1A2B-3C4D:DCIM/IMG_9.jpg"),
        )

        assertEquals(listOf("primary:DCIM/Camera/IMG_2.jpg", "1A2B-3C4D:DCIM/IMG_9.jpg"), kept(listed, trashed))
    }

    @Test
    fun aFileIsToldByWhereItIsNotByItsName() {
        val trashed = setOf("$root/DCIM/Camera/IMG_1.jpg")
        val listed = listOf(
            image("primary:DCIM/Camera/IMG_1.jpg"),
            image("primary:DCIM/Other/IMG_1.jpg"), // the same name in another folder
            image("1A2B-3C4D:DCIM/Camera/IMG_1.jpg"), // and in the same folder of another volume
        )

        assertEquals(listOf("primary:DCIM/Other/IMG_1.jpg", "1A2B-3C4D:DCIM/Camera/IMG_1.jpg"), kept(listed, trashed))
    }

    @Test
    fun withNothingInTheTrashTheListIsLeftAsItIs() {
        val listed = listOf(image("primary:DCIM/Camera/IMG_1.jpg"))

        assertSame(listed, SystemTrash.withoutTrashed(listed, emptySet(), root))
    }

    @Test
    fun whereThePrimaryVolumeIsNotKnownItsFilesAreKept() {
        // Their paths cannot be worked out, so nothing says that they are in the Trash.
        val trashed = setOf("$root/DCIM/Camera/IMG_1.jpg", "null/DCIM/Camera/IMG_1.jpg", "/storage/1A2B-3C4D/DCIM/IMG_9.jpg")
        val listed = listOf(image("primary:DCIM/Camera/IMG_1.jpg"), image("1A2B-3C4D:DCIM/IMG_9.jpg"))

        assertEquals(listOf("primary:DCIM/Camera/IMG_1.jpg"), kept(listed, trashed, primaryRoot = null))
    }

    @Test
    fun onlyTheDevicesOwnStorageProviderSaysWhereAFileIs() {
        assertEquals("$root/DCIM/Camera/IMG_1.jpg", SystemTrash.pathOf("com.android.externalstorage.documents|primary:DCIM/Camera/IMG_1.jpg", root))
        assertEquals("/storage/1A2B-3C4D/DCIM/IMG_9.jpg", SystemTrash.pathOf("com.android.externalstorage.documents|1A2B-3C4D:DCIM/IMG_9.jpg", root))
        // Another provider's id may look the same and mean something else: a file in a cloud
        // folder, or one of another app, is not the file at that path of the device's storage.
        assertNull(SystemTrash.pathOf("com.example.cloud.documents|primary:DCIM/Camera/IMG_1.jpg", root))
        assertNull(SystemTrash.pathOf("com.android.providers.media.documents|image:1234", root))
        // Not a key at all: nothing says whose id it is.
        assertNull(SystemTrash.pathOf("primary:DCIM/Camera/IMG_1.jpg", root))
        assertNull(SystemTrash.pathOf("", root))
        // The primary volume is not known, so the path of a file on it is not either.
        assertNull(SystemTrash.pathOf("com.android.externalstorage.documents|primary:DCIM/Camera/IMG_1.jpg", null))
    }

    @Test
    fun aFileOfAnotherProviderIsNotTakenForTheTrashedOneWithItsId() {
        val trashed = setOf("$root/DCIM/Camera/IMG_1.jpg")
        val elsewhere = ImageEntry(
            key = "com.example.cloud.documents|primary:DCIM/Camera/IMG_1.jpg",
            uri = Uri.parse("content://com.example.cloud.documents/document/primary%3ADCIM%2FCamera%2FIMG_1.jpg"),
            name = "IMG_1.jpg",
            size = 1L,
            lastModified = 1L,
            mimeType = "image/jpeg",
        )

        assertEquals(listOf(elsewhere), SystemTrash.withoutTrashed(listOf(elsewhere, image("primary:DCIM/Camera/IMG_1.jpg")), trashed, root))
    }

    @Test
    fun aDocumentIdBecomesThePathOfItsFile() {
        assertEquals("$root/DCIM/Camera/IMG_1.jpg", SystemTrash.docIdToAbsolutePath("primary:DCIM/Camera/IMG_1.jpg", root))
        assertEquals("/storage/1A2B-3C4D/DCIM/IMG_9.jpg", SystemTrash.docIdToAbsolutePath("1A2B-3C4D:DCIM/IMG_9.jpg", root))
        assertNull(SystemTrash.docIdToAbsolutePath("primary:DCIM/Camera/IMG_1.jpg", null))
    }

    @Test
    fun aFilePickedThroughTheDocumentsRootIsInTheDocumentsFolderOfThePrimaryVolume() {
        // The storage provider offers Documents as a root of its own, and names its files "home:…".
        // There is no volume called "home": taken for one, the path would be of no file at all,
        // and a photo picked through that root could never be found in the media library.
        assertEquals("$root/Documents/Scans/IMG_1.jpg", SystemTrash.docIdToAbsolutePath("home:Scans/IMG_1.jpg", root))
        assertEquals("$root/Documents/IMG_1.jpg", SystemTrash.pathOf("com.android.externalstorage.documents|home:IMG_1.jpg", root))
        // It is on the primary volume, so without that nothing is known of it either.
        assertNull(SystemTrash.docIdToAbsolutePath("home:Scans/IMG_1.jpg", null))
        // Another provider's "home" is its own business.
        assertNull(SystemTrash.pathOf("com.example.cloud.documents|home:IMG_1.jpg", root))
    }

    @Test
    fun aTrashedFileOfTheDocumentsRootIsLeftOutAsWell() {
        val trashed = setOf("$root/Documents/Scans/.trashed-1767225600-IMG_1.jpg")
        val listed = listOf(
            image("home:Scans/.trashed-1767225600-IMG_1.jpg"),
            image("home:Scans/IMG_2.jpg"),
            image("primary:Scans/.trashed-1767225600-IMG_1.jpg"), // the same name outside Documents
        )

        assertEquals(listOf("home:Scans/IMG_2.jpg", "primary:Scans/.trashed-1767225600-IMG_1.jpg"), kept(listed, trashed))
    }
}
