package pl.przeor.photocleaner.data.db

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/** The fingerprint cache against a real (in-memory) SQLite database. */
class ImageFeatureDaoTest {
    private lateinit var db: AppDatabase
    private lateinit var dao: ImageFeatureDao

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder<AppDatabase>()
            .setDriver(BundledSQLiteDriver())
            .setQueryCoroutineContext(Dispatchers.IO)
            .build()
        dao = db.imageFeatureDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun row(key: String, size: Long = 1_000L, name: String = "$key.jpg") = ImageFeatureEntity(
        key = key,
        uri = "content://docs/$key",
        name = name,
        size = size,
        lastModified = 1_700_000_000_000L,
        width = 4000,
        height = 3000,
        aHash = 1L,
        dHash = 2L,
        pHash = 3L,
        histogram = byteArrayOf(1, 2, 3, 4),
        latitude = null,
        longitude = null,
        takenAt = null,
        failed = false,
    )

    /** Data classes compare arrays by identity, so the histogram is compared separately. */
    private fun assertSameRow(expected: ImageFeatureEntity, actual: ImageFeatureEntity) {
        assertEquals(expected.copy(histogram = EMPTY), actual.copy(histogram = EMPTY))
        assertArrayEquals(expected.histogram, actual.histogram)
    }

    private suspend fun keys() = dao.getAll().map { it.key }.sorted()

    @Test
    fun `a new cache is empty`() = runBlocking {
        assertEquals(0, dao.count().first())
        assertEquals(emptyList<ImageFeatureEntity>(), dao.getAll())
    }

    @Test
    fun `a row comes back exactly as it was written`() = runBlocking {
        val full = ImageFeatureEntity(
            key = "com.android.externalstorage.documents|primary:DCIM/Camera/IMG 'quoted' ąę.jpg",
            uri = "content://com.android.externalstorage.documents/tree/primary%3ADCIM/document/primary%3ADCIM%2FIMG.jpg",
            name = "IMG 'quoted' ąę.jpg",
            size = 5_000_000_000L,
            lastModified = 1_715_954_601_123L,
            width = 12_000,
            height = 9_000,
            // Hashes use all 64 bits, the sign bit included.
            aHash = Long.MIN_VALUE,
            dHash = -1L,
            pHash = 0x7FFF_FFFF_FFFF_FFFFL,
            histogram = ByteArray(512) { (it * 7).toByte() },
            latitude = -33.865143,
            longitude = 151.209900,
            takenAt = -86_400_000L,
            failed = false,
        )
        val failed = row("broken").copy(
            width = 0, height = 0, histogram = EMPTY, failed = true,
            latitude = 0.0, longitude = 0.0, takenAt = 0L,
        )
        dao.upsertAll(listOf(full, failed))

        val read = dao.getAll().associateBy { it.key }
        assertEquals(2, read.size)
        assertSameRow(full, read.getValue(full.key))
        assertSameRow(failed, read.getValue("broken"))
    }

    @Test
    fun `no location and no date stay unknown rather than zero`() = runBlocking {
        dao.upsertAll(listOf(row("a")))
        val read = dao.getAll().single()
        assertEquals(null, read.latitude)
        assertEquals(null, read.longitude)
        assertEquals(null, read.takenAt)
    }

    @Test
    fun `writing a row again replaces it`() = runBlocking {
        dao.upsertAll(listOf(row("a", size = 1), row("b", size = 2)))
        val changed = row("a", size = 99, name = "renamed.jpg").copy(histogram = byteArrayOf(9), failed = true)
        dao.upsertAll(listOf(changed))

        val read = dao.getAll().associateBy { it.key }
        assertEquals(setOf("a", "b"), read.keys)
        assertSameRow(changed, read.getValue("a"))
        assertSameRow(row("b", size = 2), read.getValue("b"))
    }

    @Test
    fun `the same key twice in one write keeps the last one`() = runBlocking {
        dao.upsertAll(listOf(row("a", size = 1), row("a", size = 2)))
        assertEquals(listOf(2L), dao.getAll().map { it.size })
    }

    @Test
    fun `writing nothing is allowed`() = runBlocking {
        dao.upsertAll(emptyList())
        assertEquals(0, dao.count().first())
    }

    @Test
    fun `deleting by key removes those rows only`() = runBlocking {
        dao.upsertAll(listOf(row("a"), row("b"), row("c"), row("d")))
        dao.deleteByKeys(listOf("b", "d", "not there"))
        assertEquals(listOf("a", "c"), keys())
    }

    @Test
    fun `deleting no keys removes nothing`() = runBlocking {
        dao.upsertAll(listOf(row("a"), row("b")))
        dao.deleteByKeys(emptyList())
        assertEquals(listOf("a", "b"), keys())
    }

    @Test
    fun `keys are matched exactly`() = runBlocking {
        dao.upsertAll(listOf(row("photo"), row("Photo"), row("photo "), row("phot%"), row("it's")))
        dao.deleteByKeys(listOf("photo", "it's"))
        assertEquals(listOf("Photo", "phot%", "photo "), keys())
    }

    @Test
    fun `a full batch of keys is deleted in one go`() = runBlocking {
        // The scan engine removes deleted photos in batches of 400.
        val all = List(1_000) { row("k$it") }
        dao.upsertAll(all)
        dao.deleteByKeys(all.take(400).map { it.key })
        assertEquals(600, dao.count().first())
        assertEquals(all.drop(400).map { it.key }.sorted(), keys())
    }

    @Test
    fun `clear empties the cache`() = runBlocking {
        dao.upsertAll(listOf(row("a"), row("b")))
        dao.clear()
        assertEquals(emptyList<ImageFeatureEntity>(), dao.getAll())
        assertEquals(0, dao.count().first())
        // And it can be filled again.
        dao.upsertAll(listOf(row("c")))
        assertEquals(listOf("c"), keys())
    }

    @Test
    fun `the row count is reported again after every change`() = runBlocking {
        val seen = Channel<Int>(Channel.UNLIMITED)
        val watcher = launch(Dispatchers.IO) { dao.count().collect { seen.send(it) } }
        suspend fun awaitCount(expected: Int) = withTimeout(10_000) {
            do {
                val count = seen.receive()
            } while (count != expected)
        }
        try {
            awaitCount(0)
            dao.upsertAll(listOf(row("a"), row("b"), row("c")))
            awaitCount(3)
            dao.deleteByKeys(listOf("a"))
            awaitCount(2)
            dao.clear()
            awaitCount(0)
        } finally {
            watcher.cancel()
        }
    }

    private companion object {
        val EMPTY = ByteArray(0)
    }
}
