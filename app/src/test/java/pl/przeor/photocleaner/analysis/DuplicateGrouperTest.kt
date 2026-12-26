package pl.przeor.photocleaner.analysis

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class DuplicateGrouperTest {

    private val defaults = MatchSettings()
    private val original = photo("original")

    private fun group(photos: List<ImageFeatures>, settings: MatchSettings = defaults) =
        runBlocking { DuplicateGrouper.group(photos, settings) }

    private fun keys(groups: List<DuplicateGroup>) = groups.map { g -> g.items.map { it.key } }

    // --- visual rules ---------------------------------------------------------------------------

    @Test
    fun `the limit itself still matches, one bit more does not`() {
        val s = defaults.copy(dHashEnabled = false)
        assertTrue(DuplicateGrouper.matches(original, photo("b", pHash = bits(12)), s))
        assertFalse(DuplicateGrouper.matches(original, photo("b", pHash = bits(13)), s))
    }

    @Test
    fun `by default one agreeing algorithm is enough`() {
        assertTrue(DuplicateGrouper.matches(original, photo("b", pHash = bits(40), dHash = bits(12)), defaults))
        assertTrue(DuplicateGrouper.matches(original, photo("b", pHash = bits(12), dHash = bits(40)), defaults))
        assertFalse(DuplicateGrouper.matches(original, photo("b", pHash = bits(13), dHash = bits(13)), defaults))
    }

    @Test
    fun `with all must agree every enabled algorithm has to pass`() {
        val s = defaults.copy(requireAllVisual = true)
        assertTrue(DuplicateGrouper.matches(original, photo("b", pHash = bits(12), dHash = bits(12)), s))
        assertFalse(DuplicateGrouper.matches(original, photo("b", pHash = bits(2), dHash = bits(13)), s))
        assertFalse(DuplicateGrouper.matches(original, photo("b", pHash = bits(13), dHash = bits(2)), s))
    }

    @Test
    fun `a disabled algorithm has no say`() {
        val farInAHash = photo("b", aHash = bits(64))
        assertTrue(DuplicateGrouper.matches(original, farInAHash, defaults.copy(requireAllVisual = true)))
        assertFalse(
            DuplicateGrouper.matches(original, farInAHash, defaults.copy(requireAllVisual = true, aHashEnabled = true)),
        )
        // And the other way round: it cannot make a match either.
        val closeOnlyInAHash = photo("c", pHash = bits(30), dHash = bits(30))
        assertFalse(DuplicateGrouper.matches(original, closeOnlyInAHash, defaults))
        assertTrue(DuplicateGrouper.matches(original, closeOnlyInAHash, defaults.copy(aHashEnabled = true)))
    }

    @Test
    fun `each algorithm uses its own hash and its own limit`() {
        val onlyP = MatchSettings(pHashEnabled = true, dHashEnabled = false, pHashMaxDistance = 3)
        val onlyD = MatchSettings(pHashEnabled = false, dHashEnabled = true, dHashMaxDistance = 3)
        val onlyA = MatchSettings(pHashEnabled = false, dHashEnabled = false, aHashEnabled = true, aHashMaxDistance = 3)
        val p = photo("p", pHash = bits(3), dHash = bits(9), aHash = bits(9))
        val d = photo("d", pHash = bits(9), dHash = bits(3), aHash = bits(9))
        val a = photo("a", pHash = bits(9), dHash = bits(9), aHash = bits(3))
        assertEquals(listOf(true, false, false), listOf(p, d, a).map { DuplicateGrouper.matches(original, it, onlyP) })
        assertEquals(listOf(false, true, false), listOf(p, d, a).map { DuplicateGrouper.matches(original, it, onlyD) })
        assertEquals(listOf(false, false, true), listOf(p, d, a).map { DuplicateGrouper.matches(original, it, onlyA) })
    }

    @Test
    fun `colour matching compares histograms against the minimum similarity`() {
        val s = MatchSettings(pHashEnabled = false, dHashEnabled = false, histogramEnabled = true, histogramMinSimilarity = 0.75f)
        val base = photo("a", histogram = floatArrayOf(0.5f, 0.5f, 0f))
        assertTrue(DuplicateGrouper.matches(base, photo("b", histogram = floatArrayOf(0.5f, 0.25f, 0.25f)), s))
        assertFalse(DuplicateGrouper.matches(base, photo("b", histogram = floatArrayOf(0.5f, 0.125f, 0.375f)), s))
    }

    @Test
    fun `without any visual algorithm nothing matches, not even identical photos`() {
        val none = MatchSettings(pHashEnabled = false, dHashEnabled = false)
        assertFalse(DuplicateGrouper.matches(original, photo("copy"), none))
        assertFalse(DuplicateGrouper.matches(original, photo("copy"), none.copy(requireAllVisual = true)))
        assertEquals(emptyList<DuplicateGroup>(), group(listOf(original, photo("copy")), none))
    }

    // --- time -----------------------------------------------------------------------------------

    @Test
    fun `the time rule rejects look-alikes taken too far apart`() {
        val s = defaults.copy(timeEnabled = true, timeMaxMinutes = 10)
        val noon = photo("noon", takenAt = 1_000 * MINUTE)
        assertTrue(DuplicateGrouper.matches(noon, photo("b", takenAt = 1_010 * MINUTE), s))
        assertTrue(DuplicateGrouper.matches(noon, photo("b", takenAt = 990 * MINUTE), s))
        assertFalse(DuplicateGrouper.matches(noon, photo("b", takenAt = 1_010 * MINUTE + 1), s))
        assertFalse(DuplicateGrouper.matches(noon, photo("b", takenAt = 990 * MINUTE - 1), s))
        // Switched off, the same pair is a match.
        assertTrue(DuplicateGrouper.matches(noon, photo("b", takenAt = 5_000 * MINUTE), defaults))
    }

    @Test
    fun `a photo without an EXIF date is placed by its file date`() {
        val s = defaults.copy(timeEnabled = true, timeMaxMinutes = 10)
        val withExif = photo("a", takenAt = 1_000 * MINUTE, lastModified = 9_000 * MINUTE)
        assertTrue(DuplicateGrouper.matches(withExif, photo("b", lastModified = 1_005 * MINUTE), s))
        assertFalse(DuplicateGrouper.matches(withExif, photo("b", lastModified = 9_000 * MINUTE), s))
    }

    @Test
    fun `the time rule does not replace the visual check`() {
        val s = defaults.copy(timeEnabled = true)
        assertFalse(DuplicateGrouper.matches(original, photo("b", pHash = bits(40), dHash = bits(40)), s))
    }

    // --- location -------------------------------------------------------------------------------

    private val geo = defaults.copy(geoEnabled = true, geoMaxDistanceMeters = 100)
    private val here = photo("here", latitude = 52.0, longitude = 21.0)

    @Test
    fun `the location rule rejects look-alikes taken too far apart`() {
        // 0.0005° of latitude is about 56 m, 0.0015° about 167 m.
        assertTrue(DuplicateGrouper.matches(here, photo("b", latitude = 52.0005, longitude = 21.0), geo))
        assertFalse(DuplicateGrouper.matches(here, photo("b", latitude = 52.0015, longitude = 21.0), geo))
        assertTrue(DuplicateGrouper.matches(here, photo("b", latitude = 52.0015, longitude = 21.0), geo.copy(geoMaxDistanceMeters = 250)))
    }

    @Test
    fun `a photo without a location passes the location rule unless told otherwise`() {
        val nowhere = photo("nowhere")
        assertTrue(DuplicateGrouper.matches(here, nowhere, geo))
        assertTrue(DuplicateGrouper.matches(nowhere, here, geo))
        assertTrue(DuplicateGrouper.matches(nowhere, photo("also nowhere"), geo))
        val strict = geo.copy(geoSkipIfMissing = false)
        assertFalse(DuplicateGrouper.matches(here, nowhere, strict))
        assertFalse(DuplicateGrouper.matches(nowhere, here, strict))
        assertFalse(DuplicateGrouper.matches(nowhere, photo("also nowhere"), strict))
    }

    @Test
    fun `half a location is no location`() {
        val broken = photo("broken", latitude = 10.0, longitude = null)
        assertTrue(DuplicateGrouper.matches(here, broken, geo))
        assertFalse(DuplicateGrouper.matches(here, broken, geo.copy(geoSkipIfMissing = false)))
        // 0°, 0° is a place, not "unknown".
        assertFalse(DuplicateGrouper.matches(here, photo("zero", latitude = 0.0, longitude = 0.0), geo))
    }

    @Test
    fun `the pixel count does not overflow for huge pictures`() {
        assertEquals(2_500_000_000L, photo("huge", width = 50_000, height = 50_000).pixels)
    }

    // --- grouping -------------------------------------------------------------------------------

    @Test
    fun `fewer than two photos make no group`() {
        assertEquals(emptyList<DuplicateGroup>(), group(emptyList()))
        assertEquals(emptyList<DuplicateGroup>(), group(listOf(original)))
    }

    @Test
    fun `photos that match nothing are left out`() {
        val photos = listOf(
            photo("a1"), photo("a2", pHash = bits(3)),
            photo("loner", pHash = bits(40), dHash = bits(40)),
        )
        assertEquals(listOf(setOf("a1", "a2")), keys(group(photos)).map { it.toSet() })
    }

    @Test
    fun `a chain of matches is one group even when its ends do not match`() {
        // a–b and b–c are 10 bits apart, a–c 20: more than the limit of 12.
        val s = defaults.copy(dHashEnabled = false)
        val a = photo("a", pHash = 0L)
        val b = photo("b", pHash = bits(10))
        val c = photo("c", pHash = bits(20))
        assertFalse(DuplicateGrouper.matches(a, c, s))
        assertEquals(listOf(setOf("a", "b", "c")), keys(group(listOf(a, c, b), s)).map { it.toSet() })
    }

    @Test
    fun `separate scenes become separate groups`() {
        val far = bits(64)
        val photos = listOf(
            photo("x1"), photo("y1", pHash = far, dHash = far),
            photo("x2", pHash = bits(2)), photo("y2", pHash = far xor bits(2), dHash = far),
            photo("x3", dHash = bits(5)),
        )
        assertEquals(
            setOf(setOf("x1", "x2", "x3"), setOf("y1", "y2")),
            keys(group(photos)).map { it.toSet() }.toSet(),
        )
    }

    @Test
    fun `the best photo comes first, most pixels, then largest file, then oldest`() {
        val photos = listOf(
            photo("small", width = 2000, height = 1500, size = 9_000_000),
            photo("big light old", width = 4000, height = 3000, size = 2_000_000, takenAt = 100),
            photo("big heavy", width = 4000, height = 3000, size = 5_000_000, takenAt = 300),
            photo("big light new", width = 4000, height = 3000, size = 2_000_000, takenAt = 200),
            photo("same pixels, turned", width = 3000, height = 4000, size = 2_000_000, lastModified = 50),
        )
        assertEquals(
            listOf(listOf("big heavy", "same pixels, turned", "big light old", "big light new", "small")),
            keys(group(photos)),
        )
    }

    @Test
    fun `a group knows what deleting everything but the best frees`() {
        val g = group(
            listOf(
                photo("keep", width = 4000, height = 3000, size = 4_000_000),
                photo("drop 1", width = 2000, height = 1500, size = 1_500_000),
                photo("drop 2", width = 1000, height = 750, size = 500_000),
            ),
        ).single()
        assertEquals("keep", g.id)
        assertEquals(6_000_000L, g.totalBytes)
        assertEquals(2_000_000L, g.reclaimableBytes)
    }

    @Test
    fun `the group that frees the most space comes first`() {
        val far = bits(64)
        val photos = listOf(
            photo("minor 1", size = 100), photo("minor 2", size = 100),
            photo("major 1", pHash = far, dHash = far, size = 9_000), photo("major 2", pHash = far, dHash = far, size = 8_000),
        )
        assertEquals(listOf(8_000L, 100L), group(photos).map { it.reclaimableBytes })
    }

    @Test
    fun `the result does not depend on the order of the photos`() {
        val photos = scenes(Random(7), count = 60)
        val expected = keys(group(photos)).map { it.toSet() }.toSet()
        repeat(5) { round ->
            val shuffled = photos.shuffled(Random(round))
            assertEquals(expected, keys(group(shuffled)).map { it.toSet() }.toSet())
        }
    }

    @Test
    fun `with the time rule on the groups are the same as comparing every pair`() {
        // The grouper sorts by time and stops looking once a photo is outside the window; that
        // shortcut must not change the answer.
        for (seed in 1..8) {
            val photos = scenes(Random(seed), count = 150)
            for (minutes in listOf(1, 10, 60)) {
                val s = defaults.copy(timeEnabled = true, timeMaxMinutes = minutes)
                val actual = keys(group(photos, s)).map { it.toSet() }.toSet()
                assertEquals("seed $seed, $minutes min", everyPair(photos, s), actual)
                assertTrue("seed $seed, $minutes min: nothing to compare", minutes < 10 || actual.isNotEmpty())
            }
        }
    }

    @Test
    fun `without the time rule the groups are the same as comparing every pair`() {
        for (seed in 1..4) {
            val photos = scenes(Random(seed), count = 150)
            val actual = keys(group(photos)).map { it.toSet() }.toSet()
            assertEquals("seed $seed", everyPair(photos, defaults), actual)
            assertTrue(actual.isNotEmpty())
        }
    }

    @Test
    fun `a narrower time window never merges more`() {
        val photos = scenes(Random(3), count = 150)
        val wide = group(photos, defaults.copy(timeEnabled = true, timeMaxMinutes = 60)).sumOf { it.items.size }
        val narrow = group(photos, defaults.copy(timeEnabled = true, timeMaxMinutes = 1)).sumOf { it.items.size }
        assertTrue("$narrow <= $wide", narrow <= wide)
        assertTrue(narrow < photos.size)
    }

    /** Photos of a dozen scenes, a few noisy shots of each, spread over about three hours. */
    private fun scenes(random: Random, count: Int): List<ImageFeatures> {
        val sceneHashes = List(12) { random.nextLong() to random.nextLong() }
        fun noisy(hash: Long): Long {
            var out = hash
            repeat(random.nextInt(0, 9)) { out = out xor (1L shl random.nextInt(64)) }
            return out
        }
        return List(count) { i ->
            val (p, d) = sceneHashes[random.nextInt(sceneHashes.size)]
            photo(
                key = "p$i",
                pHash = noisy(p),
                dHash = noisy(d),
                size = random.nextLong(100_000, 9_000_000),
                takenAt = if (random.nextInt(4) == 0) null else random.nextLong(0, 180 * MINUTE),
                lastModified = random.nextLong(0, 180 * MINUTE),
            )
        }
    }

    /** The plain definition of a group: photos connected by matching pairs, however far apart. */
    private fun everyPair(photos: List<ImageFeatures>, s: MatchSettings): Set<Set<String>> {
        val groupOf = photos.associate { it.key to mutableSetOf(it.key) }.toMutableMap()
        for (i in photos.indices) for (j in i + 1 until photos.size) {
            if (!DuplicateGrouper.matches(photos[i], photos[j], s)) continue
            val a = groupOf.getValue(photos[i].key)
            val b = groupOf.getValue(photos[j].key)
            if (a === b) continue
            a += b
            b.forEach { groupOf[it] = a }
        }
        return groupOf.values.filter { it.size > 1 }.map { it.toSet() }.toSet()
    }
}
