package vn.uit.healthos.feature.widget

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.uit.healthos.feature.climate.OutdoorWarning

class TodayRawTest {
    @Test fun storedClimateIsFreshForThreeHours() {
        val climate = StoredClimate(34.0, OutdoorWarning.NONE, fetchedAtMs = 1_000_000L)
        assertTrue(climate.isFresh(1_000_000L + 2 * 60 * 60_000L))
        assertTrue(climate.isFresh(1_000_000L + StoredClimate.MAX_AGE_MS))
        assertFalse(climate.isFresh(1_000_000L + StoredClimate.MAX_AGE_MS + 1))
        assertFalse(climate.isFresh(999_999L)) // a reading from the future is not trusted
    }

    @Test fun serverWaterAheadNeedsADashboardFetchedToday() {
        assertFalse(serverWaterAhead(null, java.time.LocalDate.of(2026, 12, 14), 500))
    }
}
