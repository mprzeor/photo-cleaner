package pl.przeor.photocleaner.timeline.model

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit

class ZoneResolverTest {
    private val device: ZoneId = ZoneId.of("Europe/Warsaw")
    private val dubai = ZoneOffset.ofHours(4)
    private val t0 = 1_714_557_600_000L // 2024-05-01T10:00:00Z
    private val hour = TimeUnit.HOURS.toMillis(1)

    private fun photo(key: String, at: Long, offset: ZoneOffset? = null) = ZoneCandidate(key, at, offset, ZoneCandidate.Kind.PHOTO)
    private fun video(key: String, at: Long, offset: ZoneOffset? = null) = ZoneCandidate(key, at, offset, ZoneCandidate.Kind.VIDEO)
    private fun undated(key: String, at: Long) = ZoneCandidate(key, at, null, ZoneCandidate.Kind.UNDATED)

    @Test
    fun dubaiVideoBorrowsTheZoneOfTheSurroundingPhotos() {
        val resolver = ZoneResolver.resolve(
            listOf(photo("p1", t0, dubai), photo("p2", t0 + 2 * hour, dubai), video("v", t0 + hour)),
            device,
        )
        assertEquals(ZoneInfo(dubai, ZoneSource.FILE), resolver.zoneOf("p1"))
        assertEquals(ZoneInfo(dubai, ZoneSource.INFERRED), resolver.zoneOf("v"))
    }

    @Test
    fun filesWithTheirOwnOffsetKeepIt() {
        val resolver = ZoneResolver.resolve(listOf(photo("p", t0, dubai), video("v", t0 + hour, ZoneOffset.ofHours(9))), device)
        assertEquals(ZoneInfo(ZoneOffset.ofHours(9), ZoneSource.FILE), resolver.zoneOf("v"))
    }

    @Test
    fun zonelessPhotosAndUndatedFilesStayInTheDeviceZone() {
        val resolver = ZoneResolver.resolve(listOf(photo("p", t0), undated("u", t0 + hour), photo("d", t0 + 2 * hour, dubai)), device)
        assertEquals(ZoneInfo(device, ZoneSource.DEVICE), resolver.zoneOf("p"))
        assertEquals(ZoneInfo(device, ZoneSource.DEVICE), resolver.zoneOf("u"))
    }

    @Test
    fun theNearestPhotoWins() {
        val resolver = ZoneResolver.resolve(
            listOf(photo("home", t0, null), photo("trip", t0 + 10 * hour, dubai), video("v1", t0 + hour), video("v2", t0 + 9 * hour)),
            device,
        )
        assertEquals(ZoneInfo(device, ZoneSource.DEVICE), resolver.zoneOf("v1"))
        assertEquals(ZoneInfo(dubai, ZoneSource.INFERRED), resolver.zoneOf("v2"))
    }

    @Test
    fun farAwayPhotosAreNotBorrowedFrom() {
        val resolver = ZoneResolver.resolve(listOf(photo("p", t0, dubai), video("v", t0 + ZoneResolver.MAX_GAP_MILLIS + hour)), device)
        assertEquals(ZoneInfo(device, ZoneSource.DEVICE), resolver.zoneOf("v"))
        assertEquals(ZoneInfo(dubai, ZoneSource.INFERRED), resolver.inferAt(t0 + ZoneResolver.MAX_GAP_MILLIS - hour))
    }

    @Test
    fun unknownKeysAndEmptyFoldersFallBackToTheDevice() {
        assertEquals(ZoneInfo(device, ZoneSource.DEVICE), ZoneResolver.empty(device).zoneOf("nope"))
        assertEquals(ZoneInfo(device, ZoneSource.DEVICE), ZoneResolver.empty(device).inferAt(t0))
    }
}
