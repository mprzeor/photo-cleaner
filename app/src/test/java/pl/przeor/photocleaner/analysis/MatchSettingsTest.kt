package pl.przeor.photocleaner.analysis

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MatchSettingsTest {

    private val defaults = MatchSettings()

    @Test
    fun `counts the enabled visual algorithms`() {
        assertEquals(2, defaults.enabledVisualCount)
        assertTrue(defaults.anyVisualEnabled)
        assertEquals(4, defaults.copy(aHashEnabled = true, histogramEnabled = true).enabledVisualCount)
        val none = defaults.copy(pHashEnabled = false, dHashEnabled = false)
        assertEquals(0, none.enabledVisualCount)
        assertFalse(none.anyVisualEnabled)
    }

    @Test
    fun `a fresh install uses the Balanced preset`() {
        assertEquals(listOf(Preset.BALANCED), Preset.entries.filter { it.isActive(defaults) })
    }

    @Test
    fun `applying a preset makes it the active one`() {
        for (preset in Preset.entries) {
            val applied = preset.apply(defaults)
            assertTrue("$preset", preset.isActive(applied))
        }
        assertFalse(Preset.STRICT.isActive(Preset.LOOSE.apply(defaults)))
        assertFalse(Preset.LOOSE.isActive(Preset.STRICT.apply(defaults)))
        assertFalse(Preset.BALANCED.isActive(Preset.STRICT.apply(defaults)))
    }

    @Test
    fun `changing one visual value by hand leaves no preset active`() {
        val tweaked = Preset.STRICT.apply(defaults).copy(pHashMaxDistance = 7)
        assertEquals(emptyList<Preset>(), Preset.entries.filter { it.isActive(tweaked) })
    }

    @Test
    fun `presets get stricter from Loose to Strict`() {
        val strict = Preset.STRICT.apply(defaults)
        val balanced = Preset.BALANCED.apply(defaults)
        val loose = Preset.LOOSE.apply(defaults)
        assertTrue(strict.pHashMaxDistance < balanced.pHashMaxDistance)
        assertTrue(balanced.pHashMaxDistance < loose.pHashMaxDistance)
        assertTrue(strict.dHashMaxDistance < balanced.dHashMaxDistance)
        assertTrue(balanced.dHashMaxDistance < loose.dHashMaxDistance)
        assertTrue(strict.requireAllVisual)
        assertFalse(balanced.requireAllVisual)
        assertTrue(loose.enabledVisualCount > balanced.enabledVisualCount)
    }

    @Test
    fun `presets leave the location and time rules alone`() {
        val base = defaults.copy(
            geoEnabled = true, geoMaxDistanceMeters = 250, geoSkipIfMissing = false,
            timeEnabled = true, timeMaxMinutes = 30,
        )
        for (preset in Preset.entries) {
            val applied = preset.apply(base)
            assertEquals("$preset", true, applied.geoEnabled)
            assertEquals("$preset", 250, applied.geoMaxDistanceMeters)
            assertEquals("$preset", false, applied.geoSkipIfMissing)
            assertEquals("$preset", true, applied.timeEnabled)
            assertEquals("$preset", 30, applied.timeMaxMinutes)
        }
    }

    @Test
    fun `location and time rules do not decide which preset is active`() {
        assertTrue(Preset.BALANCED.isActive(defaults.copy(geoEnabled = true, timeEnabled = true, timeMaxMinutes = 1)))
    }

    @Test
    fun `chips list the active rules`() {
        assertEquals(listOf("pHash ≥ 81%", "dHash ≥ 81%"), defaults.summaryChips())
        assertEquals(
            listOf("pHash ≥ 75%", "dHash ≥ 75%", "Colour ≥ 80%", "Look ≥ 70%"),
            Preset.LOOSE.apply(defaults).summaryChips(),
        )
        assertEquals(listOf("pHash ≥ 91%", "dHash ≥ 91%", "All must agree"), Preset.STRICT.apply(defaults).summaryChips())
    }

    @Test
    fun `all must agree is only mentioned when there is more than one algorithm`() {
        val one = defaults.copy(dHashEnabled = false, requireAllVisual = true)
        assertEquals(listOf("pHash ≥ 81%"), one.summaryChips())
    }

    @Test
    fun `chips show metres or kilometres, minutes or hours`() {
        fun chips(meters: Int, minutes: Int) =
            defaults.copy(geoEnabled = true, geoMaxDistanceMeters = meters, timeEnabled = true, timeMaxMinutes = minutes)
                .summaryChips().takeLast(2)
        assertEquals(listOf("GPS ≤ 100 m", "Time ≤ 10 min"), chips(100, 10))
        assertEquals(listOf("GPS ≤ 500 m", "Time ≤ 30 min"), chips(500, 30))
        assertEquals(listOf("GPS ≤ 1 km", "Time ≤ 1 h"), chips(1000, 60))
        assertEquals(listOf("GPS ≤ 5 km", "Time ≤ 24 h"), chips(5000, 1440))
    }

    @Test
    fun `chips warn when no visual algorithm is enabled`() {
        val none = defaults.copy(pHashEnabled = false, dHashEnabled = false, timeEnabled = true)
        assertEquals(listOf("Time ≤ 10 min", "No visual algorithm enabled"), none.summaryChips())
    }

    @Test
    fun `every slider stop is a value the chips can show exactly`() {
        // Kilometres and hours are shown as whole numbers, so the stops must be whole ones.
        for (m in MatchSettings.GEO_PRESETS_METERS) assertTrue("$m m", m < 1000 || m % 1000 == 0)
        for (min in MatchSettings.TIME_PRESETS_MINUTES) assertTrue("$min min", min < 60 || min % 60 == 0)
        assertEquals(MatchSettings.GEO_PRESETS_METERS.sorted(), MatchSettings.GEO_PRESETS_METERS)
        assertEquals(MatchSettings.TIME_PRESETS_MINUTES.sorted(), MatchSettings.TIME_PRESETS_MINUTES)
        assertTrue(defaults.geoMaxDistanceMeters in MatchSettings.GEO_PRESETS_METERS)
        assertTrue(defaults.timeMaxMinutes in MatchSettings.TIME_PRESETS_MINUTES)
    }
}
