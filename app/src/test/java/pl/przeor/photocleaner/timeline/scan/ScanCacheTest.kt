package pl.przeor.photocleaner.timeline.scan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import pl.przeor.photocleaner.timeline.model.CameraInfo
import pl.przeor.photocleaner.timeline.model.SamsungMarker
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

class ScanCacheTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val stamp = 1_700_000_000_000L
    private val folder = "content://com.android.externalstorage.documents/tree/primary%3ADCIM"
    private val otherFolder = "content://com.android.externalstorage.documents/tree/primary%3APictures"

    private val photo = CachedFile(
        documentId = "primary:DCIM/Camera/20240501_100000.jpg",
        name = "20240501_100000.jpg",
        folder = "Camera",
        mime = "image/jpeg",
        size = 3_456_789L,
        lastModified = 1_714_557_600_000L,
        isVideo = false,
        takenAt = 1_714_557_600_000L,
        zoneOffsetSeconds = 7_200,
        camera = CameraInfo(make = "samsung", model = "SM-S918B", software = "S918BXXS3BWK8"),
    )
    private val undatedVideo = CachedFile(
        documentId = "primary:DCIM/Zażółć gęślą jaźń 📷/film.mp4",
        name = "film.mp4",
        folder = "Zażółć gęślą jaźń 📷",
        mime = "video/mp4",
        size = 5_000_000_000L, // larger than an Int
        lastModified = 1_600_000_000_123L,
        isVideo = true,
        takenAt = null,
        zoneOffsetSeconds = null,
        camera = CameraInfo.EMPTY,
    )
    private val galaxyVideo = CachedFile(
        documentId = "primary:DCIM/Camera/20231224_180000.mp4",
        name = "20231224_180000.mp4",
        folder = "Camera",
        mime = "video/mp4",
        size = 123L,
        lastModified = 1_703_440_800_000L,
        isVideo = true,
        takenAt = -86_400_000L, // before 1970
        zoneOffsetSeconds = -34_200, // -09:30
        camera = CameraInfo(
            model = "SM-S918B",
            marketingName = "Galaxy S23 Ultra",
            androidVersion = "14",
            samsungMarkers = setOf(SamsungMarker.SMTA, SamsungMarker.SEF_TRAILER),
        ),
    )
    /** Zeros and empty texts are values, not "absent". */
    private val zeros = CachedFile("id", "n", "", "", 0L, 0L, false, 0L, 0, CameraInfo(make = "", samsungMarkers = SamsungMarker.entries.toSet()))
    private val samples = listOf(photo, undatedVideo, galaxyVideo, zeros)

    private val warsaw = "Europe/Warsaw"
    private val tokyo = "Asia/Tokyo"

    /** An older camera: its EXIF says "10:00" and nothing about the zone. */
    private val zonelessPhoto = photo.copy(documentId = "primary:DCIM/Camera/DSC_0001.jpg", name = "DSC_0001.jpg", zoneOffsetSeconds = null)

    private fun encode(files: List<CachedFile>, stamp: Long = this.stamp, folder: String = this.folder, zone: String = warsaw): ByteArray =
        ByteArrayOutputStream().also { ScanCacheCodec.write(it, stamp, folder, zone, files) }.toByteArray()

    private fun decode(data: ByteArray, stamp: Long = this.stamp, folder: String = this.folder, zone: String = warsaw): List<CachedFile>? =
        ScanCacheCodec.read(ByteArrayInputStream(data), stamp, folder, zone)

    // ---- codec ----------------------------------------------------------------------------

    @Test
    fun whatIsWrittenComesBackUnchanged() {
        assertEquals(samples, decode(encode(samples)))
        assertEquals(emptyList<CachedFile>(), decode(encode(emptyList())))
    }

    @Test
    fun longTextsAndManyFilesSurvive() {
        val long = photo.copy(camera = CameraInfo(software = "x".repeat(100_000)))
        assertEquals(listOf(long), decode(encode(listOf(long))))

        val many = List(5_000) { photo.copy(documentId = "primary:DCIM/$it.jpg", name = "$it.jpg", size = it.toLong()) }
        assertEquals(many, decode(encode(many)))
    }

    @Test
    fun aCacheOfAnotherBuildOrFolderIsNotUsed() {
        val data = encode(samples)
        assertNull(decode(data, stamp = stamp + 1))
        assertNull(decode(data, folder = otherFolder))
    }

    @Test
    fun dataCutShortAnywhereIsRejected() {
        val data = encode(samples)
        for (length in 0 until data.size) assertNull("cut to $length bytes", decode(data.copyOf(length)))
    }

    @Test
    fun anyDamagedByteIsNoticed() {
        val data = encode(samples)
        for (position in data.indices) {
            val damaged = data.copyOf().also { it[position] = (it[position].toInt() xor 0x01).toByte() }
            assertNull("byte $position", decode(damaged))
        }
    }

    @Test
    fun otherContentIsRejected() {
        assertNull(decode(ByteArray(0)))
        assertNull(decode(ByteArray(64)))
        assertNull(decode("this is not a cache at all, just some text".toByteArray()))
    }

    // ---- deciding what has to be read again --------------------------------------------------

    @Test
    fun onlyADateWithoutItsOwnZoneDependsOnWhereTheDeviceWas() {
        assertTrue(zonelessPhoto.dateReadInDeviceZone)
        assertFalse(photo.dateReadInDeviceZone)        // the camera stored +02:00 with it
        assertFalse(undatedVideo.dateReadInDeviceZone) // no date at all
        assertFalse(zeros.dateReadInDeviceZone)        // an offset of zero is an offset
    }

    @Test
    fun inTheZoneItWasReadInEveryRememberedDateHolds() {
        val files = samples + zonelessPhoto
        assertEquals(files, decode(encode(files, zone = warsaw), zone = warsaw))
    }

    @Test
    fun afterTheDeviceMovedToAnotherZoneDatesWithoutTheirOwnZoneAreReadAgain() {
        // "10:00" read in Warsaw is not the moment "10:00" is in Tokyo, so that file has to be opened again.
        val files = samples + zonelessPhoto

        val inTokyo = decode(encode(files, zone = warsaw), zone = tokyo)

        assertEquals(samples, inTokyo)
    }

    @Test
    fun theStoreRemembersTheZoneTheFilesWereReadIn() {
        val store = ScanCacheStore(dir, stamp)
        store.save(folder, listOf(photo, zonelessPhoto), zone = warsaw)

        assertEquals(listOf(photo), store.load(folder, zone = tokyo))
        assertEquals(listOf(photo, zonelessPhoto), store.load(folder, zone = warsaw))

        // Saved again after the scan in Tokyo, everything holds there.
        store.save(folder, listOf(photo, zonelessPhoto), zone = tokyo)
        assertEquals(listOf(photo, zonelessPhoto), store.load(folder, zone = tokyo))
    }

    @Test
    fun aFileIsKnownOnlyWhileSizeAndTimeStayTheSame() {
        assertTrue(photo.stillDescribes(photo.size, photo.lastModified, isVideo = false))
        assertFalse(photo.stillDescribes(photo.size + 1, photo.lastModified, isVideo = false))
        assertFalse(photo.stillDescribes(photo.size, photo.lastModified + 1_000, isVideo = false))
        assertFalse(photo.stillDescribes(photo.size, photo.lastModified - 1, isVideo = false))
        assertFalse(photo.stillDescribes(photo.size, photo.lastModified, isVideo = true))
    }

    @Test
    fun aProviderWithoutModificationTimesGivesNothingToCompare() {
        assertFalse(zeros.stillDescribes(zeros.size, 0L, isVideo = false))
        assertFalse(photo.copy(lastModified = 0L).stillDescribes(photo.size, 0L, isVideo = false))
    }

    // ---- store ----------------------------------------------------------------------------

    private val dir: File by lazy { File(temp.root, "scan-cache") }

    private fun cacheFiles(): List<File> = dir.listFiles().orEmpty().filter { it.name.endsWith(".scan") }

    @Test
    fun nothingIsRememberedBeforeTheFirstSave() {
        assertNull(ScanCacheStore(dir, stamp).load(folder))
    }

    @Test
    fun eachFolderKeepsItsOwnLatestList() {
        val store = ScanCacheStore(dir, stamp)
        store.save(folder, samples)
        store.save(otherFolder, listOf(zeros))
        store.save(folder, listOf(photo, galaxyVideo))

        // A new instance reads what the previous one stored: this is what survives a restart.
        val reopened = ScanCacheStore(dir, stamp)
        assertEquals(listOf(photo, galaxyVideo), reopened.load(folder))
        assertEquals(listOf(zeros), reopened.load(otherFolder))
        assertEquals(2, cacheFiles().size)

        reopened.clear(folder)
        assertNull(reopened.load(folder))
        assertEquals(listOf(zeros), reopened.load(otherFolder))
    }

    @Test
    fun aCacheWrittenByAnotherBuildIsDropped() {
        ScanCacheStore(dir, stamp).save(folder, samples)
        assertNull(ScanCacheStore(dir, stamp + 60_000).load(folder))
        assertTrue(cacheFiles().isEmpty())
    }

    @Test
    fun aDamagedCacheIsDroppedAndTheNextSaveWorks() {
        val store = ScanCacheStore(dir, stamp)
        store.save(folder, samples)
        val file = cacheFiles().single()
        file.writeBytes(file.readBytes().copyOf(40))

        assertNull(store.load(folder))
        assertFalse(file.exists())
        store.save(folder, samples)
        assertEquals(samples, store.load(folder))
    }

    @Test
    fun aSaveThatNeverFinishedLeavesThePreviousCacheInPlace() {
        val store = ScanCacheStore(dir, stamp)
        store.save(folder, samples)
        // What a killed save leaves behind: a partial file next to the real one.
        val leftover = File(dir, cacheFiles().single().name + ".tmp").also { it.writeBytes(ByteArray(10)) }

        assertEquals(samples, store.load(folder))
        store.save(otherFolder, listOf(zeros))
        assertFalse(leftover.exists())
        assertEquals(samples, store.load(folder))
    }

    @Test
    fun onlyTheMostRecentlySavedFoldersAreKept() {
        val store = ScanCacheStore(dir, stamp, maxFolders = 2)
        val folders = listOf("content://tree/a", "content://tree/b", "content://tree/c")
        folders.forEachIndexed { index, name ->
            val before = cacheFiles().toSet()
            store.save(name, listOf(photo.copy(size = index.toLong())))
            // Date the new file as if the saves were a day apart.
            (cacheFiles() - before).single().setLastModified(1_000_000_000_000L + index * 86_400_000L)
        }

        assertNull(store.load(folders[0]))
        assertEquals(listOf(photo.copy(size = 1L)), store.load(folders[1]))
        assertEquals(listOf(photo.copy(size = 2L)), store.load(folders[2]))
        assertEquals(2, cacheFiles().size)
    }
}
