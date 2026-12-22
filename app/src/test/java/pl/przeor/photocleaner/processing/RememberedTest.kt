package pl.przeor.photocleaner.processing

import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.przeor.photocleaner.data.db.ImageFeatureEntity
import pl.przeor.photocleaner.data.media.ImageEntry

/** What a scan takes from the cache, and what it says about the files it did not read again. */
class RememberedTest {

    private fun listed(name: String, size: Long = 100L, lastModified: Long = 1_000L, grant: String = "now") = ImageEntry(
        key = "docs|primary:DCIM/$name",
        uri = Uri.parse("content://docs/tree/$grant/document/primary%3ADCIM%2F$name"),
        name = name,
        size = size,
        lastModified = lastModified,
        mimeType = "image/jpeg",
    )

    /** The row a scan left for [entry] when it could read it. */
    private fun read(entry: ImageEntry) = ImageFeatureEntity.failed(entry).copy(width = 4000, height = 3000, failed = false)

    private fun cacheOf(vararg rows: ImageFeatureEntity) = rows.associateBy { it.key }

    @Test
    fun `a file with the size and time of its row is taken from the cache`() {
        val a = listed("a.jpg")
        val b = listed("b.jpg")

        val known = remembered(listOf(a, b), cacheOf(read(a), read(b)))

        assertEquals(2, known.cached)
        assertEquals(0, known.failed)
        assertTrue(known.toProcess.isEmpty())
        assertEquals(listOf("a.jpg", "b.jpg"), known.results.map { it?.name })
    }

    @Test
    fun `a file that is new or has changed is read`() {
        val kept = listed("kept.jpg")
        val grown = listed("grown.jpg", size = 200L)
        val touched = listed("touched.jpg", lastModified = 2_000L)
        val new = listed("new.jpg")
        val cache = cacheOf(read(kept), read(listed("grown.jpg")), read(listed("touched.jpg")))

        val known = remembered(listOf(kept, grown, touched, new), cache)

        assertEquals(1, known.cached)
        assertEquals(listOf(1, 2, 3), known.toProcess)
        assertEquals(listOf("kept.jpg", null, null, null), known.results.map { it?.name })
    }

    @Test
    fun `a file that could not be read before still counts as one that could not be read`() {
        // Its row is kept so that it is not tried again every scan. The scan that found it
        // unreadable said so; without this, every scan after it would report nothing wrong.
        val good = listed("good.jpg")
        val broken = listed("broken.jpg")
        val alsoBroken = listed("also-broken.jpg")
        val cache = cacheOf(read(good), ImageFeatureEntity.failed(broken), ImageFeatureEntity.failed(alsoBroken))

        val known = remembered(listOf(good, broken, alsoBroken), cache)

        assertEquals(3, known.cached)
        assertEquals(2, known.failed)
        assertTrue(known.toProcess.isEmpty())
    }

    @Test
    fun `a file that could not be read and has changed since is tried again and not counted yet`() {
        val broken = listed("broken.jpg", size = 300L)

        val known = remembered(listOf(broken), cacheOf(ImageFeatureEntity.failed(listed("broken.jpg"))))

        assertEquals(0, known.cached)
        assertEquals(0, known.failed)
        assertEquals(listOf(0), known.toProcess)
        assertNull(known.results[0])
    }

    @Test
    fun `a row from the cache points to the file as it is listed now`() {
        // The folder was picked again, so the address the row was saved with no longer opens.
        val now = listed("a.jpg", grant = "now")
        val row = read(listed("a.jpg", grant = "before"))

        val known = remembered(listOf(now), cacheOf(row))

        assertEquals(now.uri.toString(), known.results[0]?.uri)
        assertEquals(row.copy(uri = now.uri.toString()), known.results[0])
    }

    @Test
    fun `rows of files that are not listed are left out`() {
        val a = listed("a.jpg")

        val known = remembered(listOf(a), cacheOf(read(a), read(listed("gone.jpg")), ImageFeatureEntity.failed(listed("gone-too.jpg"))))

        assertEquals(1, known.results.size)
        assertEquals(1, known.cached)
        assertEquals(0, known.failed)
    }

    // --- the key of a file another part of the app has written to ---------------------------------

    private val storage = "content://com.android.externalstorage.documents"

    @Test
    fun `a file has one key through whichever picked folder it is reached`() {
        val key = ImageEntry.keyOf("com.android.externalstorage.documents", "primary:DCIM/Camera/IMG 1.jpg")

        assertEquals("com.android.externalstorage.documents|primary:DCIM/Camera/IMG 1.jpg", key)
        // As the Geo part addresses it, through the folder picked there, and as a scan here would.
        assertEquals(key, cacheKeyOf("$storage/tree/primary%3ADCIM/document/primary%3ADCIM%2FCamera%2FIMG%201.jpg"))
        assertEquals(key, cacheKeyOf("$storage/tree/primary%3ADCIM%2FCamera/document/primary%3ADCIM%2FCamera%2FIMG%201.jpg"))
        assertEquals(key, cacheKeyOf("$storage/document/primary%3ADCIM%2FCamera%2FIMG%201.jpg"))
    }

    @Test
    fun `a file of Documents has one key under both its ids`() {
        // Written to through one of them and scanned through the other: with a key for each, the
        // row of the file as it was would stay, and pass for the file once it has its time back.
        val authority = "com.android.externalstorage.documents"
        val key = ImageEntry.keyOf(authority, "primary:Documents/Scans/a.jpg")

        assertEquals("$authority|primary:Documents/Scans/a.jpg", key)
        assertEquals("what a scan of the Documents root gives it", key, ImageEntry.keyOf(authority, "home:Scans/a.jpg"))
        assertEquals(key, cacheKeyOf("$storage/tree/home%3A/document/home%3AScans%2Fa.jpg"))
        assertEquals(key, cacheKeyOf("$storage/tree/primary%3ADocuments/document/primary%3ADocuments%2FScans%2Fa.jpg"))
    }

    @Test
    fun `the same id at another provider is another file`() {
        assertEquals(
            "com.example.cloud.documents|primary:DCIM/a.jpg",
            cacheKeyOf("content://com.example.cloud.documents/tree/primary%3ADCIM/document/primary%3ADCIM%2Fa.jpg"),
        )
    }

    @Test
    fun `what is not the address of a document has no key`() {
        assertNull(cacheKeyOf("$storage/tree/primary%3ADCIM"))
        assertNull(cacheKeyOf("$storage/tree/primary%3ADCIM/document/primary%3ADCIM/children"))
        assertNull(cacheKeyOf("file:///storage/emulated/0/DCIM/a.jpg"))
        assertNull(cacheKeyOf(""))
    }

    @Test
    fun `with nothing listed there is nothing to read`() {
        val known = remembered(emptyList(), cacheOf(read(listed("a.jpg"))))

        assertEquals(0, known.results.size)
        assertEquals(0, known.cached)
        assertEquals(0, known.failed)
        assertTrue(known.toProcess.isEmpty())
    }
}
