package pl.przeor.photocleaner.timeline

import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import pl.przeor.photocleaner.R
import pl.przeor.photocleaner.timeline.io.FileTimes
import pl.przeor.photocleaner.timeline.meta.DateWriter
import pl.przeor.photocleaner.timeline.model.MediaItem
import pl.przeor.photocleaner.timeline.model.ZoneInfo
import pl.przeor.photocleaner.timeline.model.ZoneSource
import java.time.ZoneOffset

class UiStateTest {
    private val may1st = 1_714_557_600_000L // 2024-05-01T10:00:00Z

    private fun item(name: String, folder: String = "", takenAt: Long? = may1st, zoneOffset: ZoneOffset? = ZoneOffset.ofHours(2)) = MediaItem(
        uri = Uri.parse("content://docs/$folder/$name"),
        documentId = "$folder/$name",
        name = name,
        folder = folder,
        mime = "image/jpeg",
        size = 1234,
        lastModified = 5678,
        isVideo = false,
        takenAt = takenAt,
        nameDate = null,
        zoneOffset = zoneOffset,
    )

    private fun changeOf(item: MediaItem) = PendingChange(
        item = item,
        newTime = may1st + 86_400_000L,
        zone = ZoneOffset.UTC,
        zoneSource = ZoneSource.DEVICE,
        support = DateWriter.Support.EXIF,
        currentZone = ZoneInfo(ZoneOffset.UTC, ZoneSource.DEVICE),
    )

    private val inTrip = item("IMG-1.jpg", folder = "Trip")
    private val pending = changeOf(inTrip)

    @Test
    fun `a change goes on while its file is listed as the dialog shows it`() {
        assertNull(pending.staleIn(listOf(item("other.jpg"), inTrip), saving = false))

        // The scan listed the file again: the item is another object, and what the dialog does
        // not show of it – its size, its modification time – may be different by now.
        val touched = inTrip.copy(size = 9999, lastModified = 1)
        assertNull(pending.staleIn(listOf(touched), saving = false))
    }

    @Test
    fun `a change is dropped when the scan did not find its file again`() {
        // The dialog was opened on the list of the scan before; this one then could not list "Trip".
        assertEquals(StalePending.NOT_LISTED, pending.staleIn(listOf(item("other.jpg")), saving = false))
        assertEquals(StalePending.NOT_LISTED, pending.staleIn(emptyList(), saving = false))

        // A file of the same name in another folder is another file, whatever it holds.
        assertEquals(StalePending.NOT_LISTED, pending.staleIn(listOf(item("IMG-1.jpg", folder = "Other")), saving = false))
    }

    @Test
    fun `a change is dropped when the scan read another date from its file than the dialog shows`() {
        // Another app changed the file after it was listed. Confirmed, the change would
        // replace a date that the dialog never showed.
        val redated = inTrip.copy(takenAt = may1st + 3_600_000L)
        assertEquals(StalePending.CHANGED, pending.staleIn(listOf(redated), saving = false))

        val undatedNow = inTrip.copy(takenAt = null)
        assertEquals(StalePending.CHANGED, pending.staleIn(listOf(undatedNow), saving = false))

        // The other way round: the dialog offers a date for a file "without one" that has one now.
        val undated = item("IMG-2.jpg", takenAt = null, zoneOffset = null)
        assertEquals(StalePending.CHANGED, changeOf(undated).staleIn(listOf(undated.copy(takenAt = may1st)), saving = false))
    }

    @Test
    fun `a change is dropped when its file names another zone or none now`() {
        assertEquals(StalePending.CHANGED, pending.staleIn(listOf(inTrip.copy(zoneOffset = ZoneOffset.ofHours(1))), saving = false))
        assertEquals(StalePending.CHANGED, pending.staleIn(listOf(inTrip.copy(zoneOffset = null)), saving = false))
    }

    @Test
    fun `a change is dropped when its file could not be read this time`() {
        // Such a file is shown without a date, but may have one: the write reads it again first,
        // and only for an item that says it was not read.
        val undated = item("IMG-2.jpg", takenAt = null, zoneOffset = null)
        val unread = undated.copy(metadataRead = false)

        assertEquals(StalePending.CHANGED, changeOf(undated).staleIn(listOf(unread), saving = false))
    }

    @Test
    fun `a write that is under way is left to finish`() {
        assertNull(pending.staleIn(emptyList(), saving = true))
        assertNull(pending.staleIn(listOf(inTrip.copy(takenAt = null)), saving = true))
    }

    @Test
    fun `an undo says so when the modification time could not be put back`() {
        assertEquals(R.string.undo_done_no_file_time, undoneMessage(FileTimes.Result.NO_PERMISSION))
        assertEquals(R.string.undo_done_file_time_failed, undoneMessage(FileTimes.Result.FAILED))
    }

    @Test
    fun `an undo says nothing about a modification time that is back, or that the app cannot set there at all`() {
        assertEquals(R.string.undo_done, undoneMessage(FileTimes.Result.UPDATED))
        assertEquals(R.string.undo_done, undoneMessage(FileTimes.Result.UNSUPPORTED_LOCATION))
    }

    @Test
    fun `no change stays no change`() {
        val none: PendingChange? = null

        assertNull(none.staleIn(emptyList(), saving = false))
        assertNull(none.staleIn(listOf(inTrip), saving = true))
    }
}
