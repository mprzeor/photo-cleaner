package pl.przeor.photocleaner.geo.scan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.przeor.photocleaner.geo.model.MatchableFile
import pl.przeor.photocleaner.geo.model.Need
import pl.przeor.photocleaner.geo.vision.SignatureExtractor
import pl.przeor.photocleaner.geo.vision.SyntheticImages
import pl.przeor.photocleaner.geo.vision.VisualSignature
import pl.przeor.photocleaner.geo.vision.VisualSimilarity

class CandidateFinderTest {

    private data class F(
        override val name: String,
        override val hasGps: Boolean = false,
        override val isVideo: Boolean = false,
        override val captureTime: Long? = null,
        override val visual: VisualSignature? = null,
    ) : MatchableFile

    private val t0 = 1_714_557_600_000L
    private val minute = 60_000L
    private val day = 86_400_000L

    private val meadow = SignatureExtractor.extract(SyntheticImages.landscape())
    private val meadowAgain = SignatureExtractor.extract(SyntheticImages.landscape(shift = 0.08f, horizon = 0.42f, brightness = 1.08f, seed = 7L))
    private val city = SignatureExtractor.extract(SyntheticImages.nightCity())

    // ---------------------------------------------------------------- needs

    @Test
    fun `only a missing position is a need`() {
        assertEquals(setOf(Need.GPS), F("a.jpg").needs)
        assertEquals(setOf(Need.GPS), F("a.jpg", captureTime = t0).needs)
        assertTrue(F("a.jpg", hasGps = true).needs.isEmpty())
        // A file with a position but no known date is complete: dates are never copied.
        assertTrue(F("a.jpg", hasGps = true, captureTime = null).needs.isEmpty())
    }

    @Test
    fun `file lacking nothing gets no proposals`() {
        val a = F("a.jpg", hasGps = true, captureTime = t0, visual = meadow)
        val pool = listOf(a, F("a (1).jpg", hasGps = true, captureTime = t0, visual = meadow))
        assertTrue(CandidateFinder.find(a, pool).isEmpty)
    }

    // ---------------------------------------------------------------- by metadata

    @Test
    fun `name matches come first and carry the time delta`() {
        val a = F("20240501_120000.jpg", captureTime = t0)
        val pool = listOf(
            F("20240501_120000 (0).jpg", hasGps = true, captureTime = t0 + 2_000),
            F("IMG_other.jpg", hasGps = true, captureTime = t0 + 1_000),
        )
        val result = CandidateFinder.find(a, pool).byMetadata
        assertEquals(listOf("20240501_120000 (0).jpg", "IMG_other.jpg"), result.map { it.file.name })
        assertEquals(CandidateFinder.Kind.NAME, result[0].kind)
        assertEquals(2_000L, result[0].timeDeltaMs)
        assertEquals(setOf(Need.GPS), result[0].provides)
        assertEquals(CandidateFinder.Kind.TIME, result[1].kind)
    }

    @Test
    fun `time tier within 30 seconds, then nearest, never duplicates`() {
        val a = F("export.jpg", captureTime = t0)
        val pool = listOf(
            F("IMG_0001.jpg", hasGps = true, captureTime = t0 - 31_000),   // outside window → nearest tier
            F("IMG_0002.jpg", hasGps = true, captureTime = t0 - 30_000),   // on the edge, earlier
            F("IMG_0003.jpg", hasGps = true, captureTime = t0 + 5_000),    // closest
            F("IMG_0004.jpg", captureTime = t0 + 1_000),                   // no GPS → useless
            F("IMG_0005.jpg", hasGps = true, captureTime = t0 + 30_001),   // outside window → nearest tier
            F("IMG_0006.jpg", hasGps = true, captureTime = null),          // unknown time → never
        )
        val result = CandidateFinder.find(a, pool).byMetadata
        assertEquals(listOf("IMG_0003.jpg", "IMG_0002.jpg", "IMG_0005.jpg", "IMG_0001.jpg"), result.map { it.file.name })
        assertEquals(listOf(CandidateFinder.Kind.TIME, CandidateFinder.Kind.TIME, CandidateFinder.Kind.NEAREST, CandidateFinder.Kind.NEAREST), result.map { it.kind })
        assertEquals(5_000L, result[0].timeDeltaMs)
        assertEquals(-30_000L, result[1].timeDeltaMs)
        assertEquals(30_001L, result[2].timeDeltaMs)
        assertTrue(result.all { it.provides == setOf(Need.GPS) })
    }

    @Test
    fun `no capture time and no preview means only name candidates`() {
        val a = F("export.jpg", captureTime = null)
        val pool = listOf(
            F("IMG_0001.jpg", hasGps = true, captureTime = t0),
            F("export (1).jpg", hasGps = true, captureTime = t0),
        )
        val result = CandidateFinder.find(a, pool)
        assertEquals(listOf("export (1).jpg"), result.byMetadata.map { it.file.name })
        assertNull(result.byMetadata[0].timeDeltaMs)
        assertTrue(result.byLooks.isEmpty())
    }

    @Test
    fun `metadata proposals are limited to four`() {
        assertEquals(4, CandidateFinder.PROPOSAL_LIMIT)
        val a = F("export.jpg", captureTime = t0)
        val pool = (1..10).map { F("IMG_%04d.jpg".format(it), hasGps = true, captureTime = t0 + it * 100_000L) }
        val result = CandidateFinder.find(a, pool).byMetadata
        assertEquals(CandidateFinder.PROPOSAL_LIMIT, result.size)
        assertEquals(listOf("IMG_0001.jpg", "IMG_0002.jpg", "IMG_0003.jpg", "IMG_0004.jpg"), result.map { it.file.name })
        assertTrue(result.all { it.kind == CandidateFinder.Kind.NEAREST })
    }

    @Test
    fun `within a tier the same media type comes first, then the closest in time`() {
        val a = F("export.mp4", isVideo = true, captureTime = t0)
        val pool = listOf(
            F("IMG_0001.jpg", hasGps = true, captureTime = t0 + 1_000),                 // closest, but a photo
            F("VID_0001.mp4", hasGps = true, isVideo = true, captureTime = t0 + 10_000),
            F("IMG_0002.jpg", hasGps = true, captureTime = t0 + 5_000),
        )
        assertEquals(listOf("VID_0001.mp4", "IMG_0001.jpg", "IMG_0002.jpg"), CandidateFinder.find(a, pool).byMetadata.map { it.file.name })
    }

    @Test
    fun `a file without a position is never proposed, whatever else matches`() {
        val a = F("export.jpg", captureTime = t0, visual = meadow)
        // Same name stem, same time, same looks, but nothing to copy from.
        val pool = listOf(F("export (1).jpg", captureTime = t0, visual = meadow))
        assertTrue(CandidateFinder.find(a, pool).isEmpty)
    }

    // ---------------------------------------------------------------- by looks

    @Test
    fun `look-alikes form their own list, whatever their date`() {
        val a = F("export.jpg", captureTime = t0, visual = meadow)
        val pool = listOf(
            F("IMG_0001.jpg", hasGps = true, captureTime = t0 + 1 * minute),
            F("IMG_0002.jpg", hasGps = true, captureTime = t0 + 2 * minute),
            F("IMG_0003.jpg", hasGps = true, captureTime = t0 + 3 * minute),
            F("IMG_0004.jpg", hasGps = true, captureTime = t0 + 4 * minute),
            F("IMG_0005.jpg", hasGps = true, captureTime = t0 + 400 * day, visual = meadowAgain), // wrong date, same place
            F("IMG_0006.jpg", hasGps = true, captureTime = t0 + 5 * minute, visual = city),       // close in time, looks different
        )
        val result = CandidateFinder.find(a, pool)
        // The metadata list is full with the four nearest in time; the look-alike is far too late for it...
        assertEquals(listOf("IMG_0001.jpg", "IMG_0002.jpg", "IMG_0003.jpg", "IMG_0004.jpg"), result.byMetadata.map { it.file.name })
        assertTrue(result.byMetadata.all { it.kind == CandidateFinder.Kind.NEAREST && it.similarity == null })
        // ...but it heads the looks list, with the (suspicious) time difference shown; the dissimilar
        // file with a preview follows, flagged as weak instead of being hidden.
        assertEquals(listOf("IMG_0005.jpg", "IMG_0006.jpg"), result.byLooks.map { it.file.name })
        val lookAlike = result.byLooks[0]
        assertEquals(CandidateFinder.Kind.VISUAL, lookAlike.kind)
        assertEquals(400 * day, lookAlike.timeDeltaMs)
        assertTrue(lookAlike.similarity!! >= VisualSimilarity.THRESHOLD)
        assertTrue(!CandidateFinder.isWeakLook(lookAlike))
        assertTrue(CandidateFinder.isWeakLook(result.byLooks[1]))
        assertEquals(6, result.all.size)
    }

    @Test
    fun `the two lists are independent, so one file may be on both`() {
        val a = F("export.jpg", captureTime = t0, visual = meadow)
        val pool = listOf(F("export (1).jpg", hasGps = true, captureTime = t0 + 1_000, visual = meadowAgain))
        val result = CandidateFinder.find(a, pool)
        assertEquals(listOf("export (1).jpg"), result.byMetadata.map { it.file.name })
        assertEquals(CandidateFinder.Kind.NAME, result.byMetadata[0].kind)
        assertTrue(result.byMetadata[0].similarity!! >= VisualSimilarity.THRESHOLD) // the chip shows how alike it looks
        assertEquals(listOf("export (1).jpg"), result.byLooks.map { it.file.name })
        assertEquals(CandidateFinder.Kind.VISUAL, result.byLooks[0].kind)
        assertEquals(2, result.all.size)
    }

    @Test
    fun `file without any date or name hint can still be matched by looks`() {
        val a = F("scan.jpg", visual = meadow)
        val pool = listOf(
            F("IMG_0001.jpg", hasGps = true, captureTime = t0, visual = city),
            F("IMG_0002.jpg", hasGps = true, captureTime = t0, visual = meadowAgain),
        )
        val result = CandidateFinder.find(a, pool)
        assertTrue(result.byMetadata.isEmpty())
        assertEquals(listOf("IMG_0002.jpg", "IMG_0001.jpg"), result.byLooks.map { it.file.name })
        assertEquals(CandidateFinder.Kind.VISUAL, result.byLooks[0].kind)
        assertNull(result.byLooks[0].timeDeltaMs)
        assertTrue(!CandidateFinder.isWeakLook(result.byLooks[0]))
        assertTrue(CandidateFinder.isWeakLook(result.byLooks[1]))
    }

    @Test
    fun `looks list orders by similarity and is limited to four`() {
        val a = F("scan.jpg", visual = meadow)
        val pool = listOf(
            F("b.jpg", hasGps = true, visual = meadowAgain),
            F("c.jpg", hasGps = true, visual = meadow),
            F("d.jpg", hasGps = true, visual = meadow),
            F("e.jpg", hasGps = true, visual = meadow),
            F("f.jpg", hasGps = true, visual = meadow),
        )
        val result = CandidateFinder.find(a, pool).byLooks
        assertEquals(listOf("c.jpg", "d.jpg", "e.jpg", "f.jpg"), result.map { it.file.name })
        assertTrue(result.all { it.similarity!! > 0.999f })
    }

    @Test
    fun `look-alikes that provide nothing and files without preview are not candidates`() {
        val a = F("scan.jpg", visual = meadow)
        val pool = listOf(
            F("useless.jpg", visual = meadow),                 // looks the same, but has no GPS
            F("blind.jpg", hasGps = true),                     // useful, but no preview → no similarity
        )
        assertTrue(CandidateFinder.find(a, pool).isEmpty)
    }

    @Test
    fun `a dissimilar file is still listed by looks, flagged as weak`() {
        val a = F("scan.jpg", visual = meadow)
        val pool = listOf(F("other.jpg", hasGps = true, visual = city))
        val result = CandidateFinder.find(a, pool)
        assertEquals(listOf("other.jpg"), result.byLooks.map { it.file.name })
        assertTrue(CandidateFinder.isWeakLook(result.byLooks[0]))
        assertTrue(result.byLooks[0].similarity!! < VisualSimilarity.THRESHOLD)
    }

    @Test
    fun `target without preview has no looks list`() {
        val a = F("scan.jpg")
        val pool = listOf(F("other.jpg", hasGps = true, visual = meadow))
        assertTrue(CandidateFinder.find(a, pool).byLooks.isEmpty())
    }
}
