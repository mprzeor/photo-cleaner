package pl.przeor.photocleaner.processing

import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.przeor.photocleaner.data.db.ImageFeatureEntity
import pl.przeor.photocleaner.data.media.ImageEntry

/** What a running scan leaves out of the cache: files another part of the app wrote to meanwhile. */
class StillCurrentTest {

    private fun row(name: String): ImageFeatureEntity = ImageFeatureEntity.failed(
        ImageEntry(
            key = "com.android.externalstorage.documents|primary:DCIM/$name",
            uri = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3ADCIM/document/primary%3ADCIM%2F$name"),
            name = name,
            size = 100L,
            lastModified = 1_000L,
            mimeType = "image/jpeg",
        ),
    ).copy(failed = false)

    @Test
    fun `a row of a file that was written to since the scan began is left out`() {
        // The scan may have read it before the write. Put down now, with the file's size and
        // time as they were and are again, the row would stand for the file from then on.
        val a = row("a.jpg")
        val b = row("b.jpg")
        val c = row("c.jpg")

        val current = stillCurrent(listOf(a, b, c), setOf(b.key))

        assertEquals(listOf("a.jpg", "c.jpg"), current.map { it.name })
    }

    @Test
    fun `with nothing written to every row goes in`() {
        val rows = listOf(row("a.jpg"), row("b.jpg"))

        assertSame(rows, stillCurrent(rows, emptySet()))
    }

    @Test
    fun `a file is told by its key, not by its name`() {
        val here = row("a.jpg")
        val elsewhere = here.copy(key = "com.android.externalstorage.documents|primary:Pictures/a.jpg")

        assertEquals(listOf(elsewhere), stillCurrent(listOf(here, elsewhere), setOf(here.key)))
    }

    @Test
    fun `nothing is left when every file was written to`() {
        val rows = listOf(row("a.jpg"), row("b.jpg"))

        assertTrue(stillCurrent(rows, rows.map { it.key }.toSet()).isEmpty())
    }

    @Test
    fun `the key a write is reported under is the one the scan gives the file`() {
        // Geo reaches the file through its own picked folder, the scan through another one.
        val row = row("a.jpg")
        val written = "content://com.android.externalstorage.documents/tree/primary%3ADCIM%2FCamera/document/primary%3ADCIM%2Fa.jpg"

        assertEquals(row.key, cacheKeyOf(written))
        assertTrue(stillCurrent(listOf(row), setOf(cacheKeyOf(written)!!)).isEmpty())
    }
}
