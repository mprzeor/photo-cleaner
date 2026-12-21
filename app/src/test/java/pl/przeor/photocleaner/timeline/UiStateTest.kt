package pl.przeor.photocleaner.timeline

import android.net.Uri
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import pl.przeor.photocleaner.timeline.meta.DateWriter
import pl.przeor.photocleaner.timeline.model.MediaItem
import pl.przeor.photocleaner.timeline.model.ZoneInfo
import pl.przeor.photocleaner.timeline.model.ZoneSource
import java.time.ZoneOffset

class UiStateTest {
    private fun item(name: String, folder: String = "", size: Long = 1234) = MediaItem(
        uri = Uri.parse("content://docs/$folder/$name"),
        documentId = "$folder/$name",
        name = name,
        folder = folder,
        mime = "image/jpeg",
        size = size,
        lastModified = 5678,
        isVideo = false,
        takenAt = null,
        nameDate = null,
    )

    private fun changeOf(item: MediaItem) = PendingChange(
        item = item,
        newTime = 1_714_557_600_000L,
        zone = ZoneOffset.UTC,
        zoneSource = ZoneSource.DEVICE,
        support = DateWriter.Support.EXIF,
        currentZone = ZoneInfo(ZoneOffset.UTC, ZoneSource.DEVICE),
    )

    private val inTrip = item("IMG-1.jpg", folder = "Trip")
    private val pending = changeOf(inTrip)

    @Test
    fun `a change waits on while its file is still listed`() {
        // The scan read the file again: the item is another object with other values, the document is the same.
        val reread = inTrip.copy(size = 9999, takenAt = 42)

        assertSame(pending, pending.stillListedIn(listOf(item("other.jpg"), reread), saving = false))
    }

    @Test
    fun `a change is dropped when the scan did not find its file again`() {
        // The dialog was opened on the remembered list; the scan then could not list "Trip".
        assertNull(pending.stillListedIn(listOf(item("other.jpg")), saving = false))
        assertNull(pending.stillListedIn(emptyList(), saving = false))

        // A file of the same name in another folder is another file.
        assertNull(pending.stillListedIn(listOf(item("IMG-1.jpg", folder = "Other")), saving = false))
    }

    @Test
    fun `a write that is under way is left to finish`() {
        assertSame(pending, pending.stillListedIn(emptyList(), saving = true))
    }

    @Test
    fun `no change stays no change`() {
        val none: PendingChange? = null

        assertNull(none.stillListedIn(listOf(inTrip), saving = false))
        assertNull(none.stillListedIn(listOf(inTrip), saving = true))
    }
}
