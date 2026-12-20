package vn.uit.healthos.feature.coach.breathing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BreathingHapticsTimingTest {

    @Test fun cancelStopsTheVibratorWhileACueCanStillBePlaying() {
        val until = BreathingHapticsTiming.activeUntil(nowElapsedMs = 10_000L, effectDurationMs = 85L)
        assertTrue(BreathingHapticsTiming.mayStillBePlaying(10_050L, until))
        assertTrue(BreathingHapticsTiming.mayStillBePlaying(10_000L + 85L + BreathingHapticsTiming.START_LATENCY_MS - 1, until))
    }

    @Test fun cancelLeavesTheVibratorAloneOnceTheCueHasEnded() {
        val until = BreathingHapticsTiming.activeUntil(nowElapsedMs = 10_000L, effectDurationMs = 85L)
        assertFalse(BreathingHapticsTiming.mayStillBePlaying(until, until))
        assertFalse(BreathingHapticsTiming.mayStillBePlaying(60_000L, until))
    }

    @Test fun nothingPlayedMeansNothingToCancel() {
        assertFalse(BreathingHapticsTiming.mayStillBePlaying(nowElapsedMs = 5_000L, activeUntilElapsedMs = 0L))
    }

    @Test fun compositionLengthAddsDelaysAndReportedDurations() {
        assertEquals(
            (0 + 12) + (180 + 12) + (220 + 12).toLong(),
            BreathingHapticsTiming.compositionDurationMs(listOf(0, 180, 220), listOf(12, 12, 12)),
        )
    }

    @Test fun unreportedPrimitiveDurationsAssumeAConservativeLength() {
        val unknown = BreathingHapticsTiming.UNKNOWN_PRIMITIVE_MS
        assertEquals(unknown, BreathingHapticsTiming.compositionDurationMs(listOf(0), null))
        assertEquals(140 + 2 * unknown, BreathingHapticsTiming.compositionDurationMs(listOf(0, 140), listOf(0, 0)))
    }
}
