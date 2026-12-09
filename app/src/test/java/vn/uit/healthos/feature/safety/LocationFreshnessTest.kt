package vn.uit.healthos.feature.safety

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocationFreshnessTest {

    @Test
    fun acceptRejectsNegativeAndFixesOlderThanThirtyMinutes() {
        assertFalse(LocationFreshness.accept(-1L))
        assertTrue(LocationFreshness.accept(0L))
        assertTrue(LocationFreshness.accept(LocationFreshness.MAX_LAST_LOCATION_AGE_MS))
        assertFalse(LocationFreshness.accept(LocationFreshness.MAX_LAST_LOCATION_AGE_MS + 1L))
    }

    @Test
    fun shouldLabelTimeOnlyWhenFixIsOlderThanTwoMinutesBeforeOccurredAt() {
        val occurredAtMs = 1_000_000L
        assertFalse(LocationFreshness.shouldLabelTime(occurredAtMs, null))
        assertFalse(LocationFreshness.shouldLabelTime(occurredAtMs, 0L))
        assertFalse(LocationFreshness.shouldLabelTime(occurredAtMs, occurredAtMs + 5_000L))
        assertFalse(LocationFreshness.shouldLabelTime(occurredAtMs, occurredAtMs - LocationFreshness.LABEL_AGE_THRESHOLD_MS))
        assertTrue(LocationFreshness.shouldLabelTime(occurredAtMs, occurredAtMs - LocationFreshness.LABEL_AGE_THRESHOLD_MS - 1L))
    }
}
