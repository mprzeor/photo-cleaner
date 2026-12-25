package pl.przeor.photocleaner.processing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import pl.przeor.photocleaner.data.media.ImageEntry

/** The key by which a file that Timeline renamed is found in the result of a Duplicates scan. */
class FeatureKeyTest {

    private val storage = "content://com.android.externalstorage.documents"

    @Test
    fun `a file has one key through whichever picked folder it is reached`() {
        val key = ImageEntry.keyOf("com.android.externalstorage.documents", "primary:DCIM/Camera/IMG 1.jpg")

        assertEquals("com.android.externalstorage.documents|primary:DCIM/Camera/IMG 1.jpg", key)
        // As Timeline addresses it, through the folder picked there, and as a scan here would.
        assertEquals(key, featureKeyOf("$storage/tree/primary%3ADCIM/document/primary%3ADCIM%2FCamera%2FIMG%201.jpg"))
        assertEquals(key, featureKeyOf("$storage/tree/primary%3ADCIM%2FCamera/document/primary%3ADCIM%2FCamera%2FIMG%201.jpg"))
        assertEquals(key, featureKeyOf("$storage/document/primary%3ADCIM%2FCamera%2FIMG%201.jpg"))
    }

    @Test
    fun `a file of Documents has one key under both its ids`() {
        // Renamed through one of them and scanned through the other: with a key for each, the
        // result of the scan would keep the file under the name it no longer has.
        val authority = "com.android.externalstorage.documents"
        val key = ImageEntry.keyOf(authority, "primary:Documents/Scans/a.jpg")

        assertEquals("$authority|primary:Documents/Scans/a.jpg", key)
        assertEquals("what a scan of the Documents root gives it", key, ImageEntry.keyOf(authority, "home:Scans/a.jpg"))
        assertEquals(key, featureKeyOf("$storage/tree/home%3A/document/home%3AScans%2Fa.jpg"))
        assertEquals(key, featureKeyOf("$storage/tree/primary%3ADocuments/document/primary%3ADocuments%2FScans%2Fa.jpg"))
    }

    @Test
    fun `the same id at another provider is another file`() {
        assertEquals(
            "com.example.cloud.documents|primary:DCIM/a.jpg",
            featureKeyOf("content://com.example.cloud.documents/tree/primary%3ADCIM/document/primary%3ADCIM%2Fa.jpg"),
        )
    }

    @Test
    fun `what is not the address of a document has no key`() {
        assertNull(featureKeyOf("$storage/tree/primary%3ADCIM"))
        assertNull(featureKeyOf("$storage/tree/primary%3ADCIM/document/primary%3ADCIM/children"))
        assertNull(featureKeyOf("file:///storage/emulated/0/DCIM/a.jpg"))
        assertNull(featureKeyOf(""))
    }
}
