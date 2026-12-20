package pl.przeor.photocleaner.timeline.scan

import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Test
import pl.przeor.photocleaner.timeline.model.MediaItem

class RememberedFilesTest {

    private fun file(name: String, opened: Boolean, takenAt: Long? = null) = MediaItem(
        uri = Uri.parse("content://docs/$name"),
        documentId = name,
        name = name,
        folder = "",
        mime = "image/jpeg",
        size = 1234,
        lastModified = 5678,
        isVideo = false,
        takenAt = takenAt,
        nameDate = null,
        metadataRead = opened,
    )

    @Test
    fun `a file that could not be opened is not remembered as a file without a date`() {
        // Remembered, it would stay "undated" until the file itself changes: nothing reads it again.
        val files = listOf(
            file("dated.jpg", opened = true, takenAt = 1_714_557_600_000L),
            file("storage-was-away.jpg", opened = false),
            file("really-undated.jpg", opened = true),
        )

        assertEquals(listOf("dated.jpg", "really-undated.jpg"), files.toCache().map { it.documentId })
    }

    @Test
    fun `what is remembered of a file is what was read from it`() {
        val cached = listOf(file("dated.jpg", opened = true, takenAt = 1_714_557_600_000L)).toCache().single()

        assertEquals(1_714_557_600_000L, cached.takenAt)
        assertEquals(1234L, cached.size)
        assertEquals(5678L, cached.lastModified)
    }
}
