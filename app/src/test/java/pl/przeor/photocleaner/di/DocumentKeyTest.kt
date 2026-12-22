package pl.przeor.photocleaner.di

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DocumentKeyTest {
    private val storage = "content://com.android.externalstorage.documents"
    private val photo = "primary%3ADCIM%2FCamera%2FIMG_0001.jpg"

    private val throughDcim = "$storage/tree/primary%3ADCIM/document/$photo"
    private val throughCamera = "$storage/tree/primary%3ADCIM%2FCamera/document/$photo"
    private val onItsOwn = "$storage/document/$photo"

    @Test
    fun `a photo reached through two picked folders is one document`() {
        assertNotEquals(throughDcim, throughCamera)
        assertTrue(DocumentKey.same(throughDcim, throughCamera))
        assertTrue(DocumentKey.same(throughCamera, onItsOwn))
        assertEquals(DocumentKey.of(throughDcim), DocumentKey.of(onItsOwn))
    }

    @Test
    fun `a document address gives the provider and the id of the document`() {
        for (address in listOf(throughDcim, throughCamera, onItsOwn)) {
            val parts = DocumentKey.parts(address)!!
            assertEquals("com.android.externalstorage.documents", parts.authority)
            assertEquals("primary:DCIM/Camera/IMG_0001.jpg", parts.documentId)
        }
    }

    @Test
    fun `a file of Documents is one document under both ids the storage provider has for it`() {
        // Geo was pointed at Documents in the picker's side bar, Timeline or Duplicates at the phone's storage.
        val throughDocuments = "$storage/tree/home%3A/document/home%3AScans%2Fa.jpg"
        val throughStorage = "$storage/tree/primary%3A/document/primary%3ADocuments%2FScans%2Fa.jpg"

        assertTrue(DocumentKey.same(throughDocuments, throughStorage))
        assertEquals("document:com.android.externalstorage.documents:primary:Documents/Scans/a.jpg", DocumentKey.of(throughDocuments))
        assertTrue(DocumentKey.same("$storage/document/home%3A", "$storage/document/primary%3ADocuments"))
        // The address itself still says what it says: that is what the file is opened by.
        assertEquals("home:Scans/a.jpg", DocumentKey.parts(throughDocuments)!!.documentId)
    }

    @Test
    fun `the storage of another profile has the same two ids, and files of its own`() {
        val theirs = "content://10@com.android.externalstorage.documents"

        assertTrue(DocumentKey.same("$theirs/document/home%3Aa.jpg", "$theirs/document/primary%3ADocuments%2Fa.jpg"))
        assertFalse(DocumentKey.same("$theirs/document/home%3Aa.jpg", "$storage/document/home%3Aa.jpg"))
        assertFalse(DocumentKey.same("$theirs/document/home%3Aa.jpg", "$storage/document/primary%3ADocuments%2Fa.jpg"))
    }

    @Test
    fun `by the id in its address a file of Documents is two, and any other file is what it always is`() {
        assertNotEquals(DocumentKey.asAddressed("$storage/document/home%3Aa.jpg"), DocumentKey.asAddressed("$storage/document/primary%3ADocuments%2Fa.jpg"))
        assertEquals(DocumentKey.asAddressed("$storage/tree/home%3A/document/home%3Aa.jpg"), DocumentKey.asAddressed("$storage/document/home%3aa.jpg"))
        for (address in listOf(throughDcim, throughCamera, onItsOwn, "content://docs/photo.jpg")) {
            assertEquals(DocumentKey.of(address), DocumentKey.asAddressed(address))
        }
    }

    @Test
    fun `nothing else is taken for a file of Documents`() {
        val throughDocuments = "$storage/document/home%3AScans%2Fa.jpg"

        for (other in listOf(
            "$storage/document/primary%3AScans%2Fa.jpg", // outside Documents
            "$storage/document/primary%3ADocuments%2Fa.jpg",
            "$storage/document/primary%3ADocumentsScans%2Fa.jpg",
            "$storage/document/1A2B-3C4D%3ADocuments%2FScans%2Fa.jpg", // Documents of a card
            "content://com.example.cloud.documents/document/home%3AScans%2Fa.jpg",
        )) {
            assertFalse(other, DocumentKey.same(throughDocuments, other))
        }
        // Another provider's "home", and a volume whose name merely begins like it.
        assertEquals("home:Scans/a.jpg", DocumentKey.oneId("com.example.cloud.documents", "home:Scans/a.jpg"))
        assertEquals("homestead:a.jpg", DocumentKey.oneId(DocumentKey.STORAGE, "homestead:a.jpg"))
    }

    @Test
    fun `an address of another shape gives neither`() {
        for (address in listOf(
            "$storage/tree/primary%3ADCIM",
            "$storage/tree/primary%3ADCIM/document/$photo/children",
            "$storage/document/",
            "content:///document/$photo",
            "file:///storage/emulated/0/DCIM/Camera/IMG_0001.jpg",
            "",
        )) {
            assertEquals(address, null, DocumentKey.parts(address))
            assertEquals(address, DocumentKey.of(address))
        }
    }

    @Test
    fun `another file, or the same id at another provider, is another document`() {
        val neighbour = "$storage/tree/primary%3ADCIM/document/primary%3ADCIM%2FCamera%2FIMG_0002.jpg"
        val elsewhere = "content://com.example.cloud.documents/tree/primary%3ADCIM/document/$photo"

        assertFalse(DocumentKey.same(throughDcim, neighbour))
        assertFalse(DocumentKey.same(throughDcim, elsewhere))
    }

    @Test
    fun `the picked folder itself is not the file of the same id inside another tree`() {
        // Same last segment, but one is a folder's children listing: not a document address.
        val children = "$storage/tree/primary%3ADCIM/document/$photo/children"

        assertFalse(DocumentKey.same(throughDcim, children))
        assertEquals(children, DocumentKey.of(children))
    }

    @Test
    fun `how the id is escaped does not matter`() {
        val lowerCase = "$storage/tree/primary%3aDCIM/document/primary%3aDCIM%2fCamera%2fIMG_0001.jpg"
        val name = "$storage/document/primary%3AZdj%C4%99cia%2FWakacje%20%2B%20g%C3%B3ry.jpg"
        val sameName = "$storage/tree/primary%3AZdj%C4%99cia/document/primary%3AZdj%c4%99cia%2FWakacje%20%2b%20g%c3%b3ry.jpg"

        assertTrue(DocumentKey.same(throughDcim, lowerCase))
        assertTrue(DocumentKey.same(name, sameName))
        assertEquals("document:com.android.externalstorage.documents:primary:Zdjęcia/Wakacje + góry.jpg", DocumentKey.of(name))
    }

    @Test
    fun `a stray percent sign is kept as it is`() {
        assertEquals("document:docs:100%.jpg", DocumentKey.of("content://docs/document/100%.jpg"))
        assertEquals("document:docs:a%zzb", DocumentKey.of("content://docs/document/a%zzb"))
    }

    @Test
    fun `an address of any other shape stands for itself`() {
        for (other in listOf("content://docs/photo.jpg", "content://media/external/images/media/42", "file:///sdcard/a.jpg", "uri", "", "content://", "content://docs/document/")) {
            assertEquals(other, DocumentKey.of(other))
            assertTrue(DocumentKey.same(other, other))
        }
        assertFalse(DocumentKey.same("content://docs/photo.jpg", "content://docs/other.jpg"))
    }
}
