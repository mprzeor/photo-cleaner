package pl.przeor.photocleaner.ui.common

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.util.Locale

class FormatTest {
    private lateinit var saved: Locale

    @Before
    fun setUp() {
        saved = Locale.getDefault()
        Locale.setDefault(Locale.US)
    }

    @After
    fun tearDown() {
        Locale.setDefault(saved)
    }

    @Test
    fun `sizes use the largest unit that fits`() {
        assertEquals("0 B", formatBytes(0))
        assertEquals("1023 B", formatBytes(1023))
        assertEquals("1 KB", formatBytes(1024))
        assertEquals("2 KB", formatBytes(1536))
        assertEquals("1.0 MB", formatBytes(1024 * 1024))
        assertEquals("4.2 MB", formatBytes(4_400_000))
        assertEquals("1.00 GB", formatBytes(1024L * 1024 * 1024))
        assertEquals("2.50 GB", formatBytes(5L * 1024 * 1024 * 512))
    }

    @Test
    fun `sizes follow the phone's number format`() {
        Locale.setDefault(Locale.forLanguageTag("pl-PL"))
        assertEquals("4,2 MB", formatBytes(4_400_000))
    }

    @Test
    fun `durations go from milliseconds to minutes`() {
        assertEquals("0 ms", formatDuration(0))
        assertEquals("999 ms", formatDuration(999))
        assertEquals("1.0 s", formatDuration(1_000))
        assertEquals("12.3 s", formatDuration(12_345))
        assertEquals("1 min 0 s", formatDuration(60_000))
        assertEquals("2 min 5 s", formatDuration(125_999))
        assertEquals("61 min 1 s", formatDuration(3_661_000))
    }

    @Test
    fun `a scan that listed every subfolder has nothing to add`() {
        assertEquals(null, unreadableFoldersNote(0))
        assertEquals(null, unreadableFoldersNote(-1))
    }

    @Test
    fun `a scan says how many subfolders it could not read`() {
        assertEquals("1 subfolder could not be read, so its photos are not in this scan.", unreadableFoldersNote(1))
        assertEquals("2 subfolders could not be read, so their photos are not in this scan.", unreadableFoldersNote(2))
        assertEquals("17 subfolders could not be read, so their photos are not in this scan.", unreadableFoldersNote(17))
    }
}
