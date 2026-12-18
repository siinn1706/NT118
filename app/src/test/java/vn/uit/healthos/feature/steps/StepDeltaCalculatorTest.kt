package vn.uit.healthos.feature.steps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class StepDeltaCalculatorTest {

    @Test
    fun firstReadingSetsBaselineAtZeroSteps() {
        val result = StepDeltaCalculator.applySensorReading(
            todayDate = "2026-11-23",
            newRawCounter = 12_000L,
            existingToday = null,
            latestOverall = null,
            nowMs = 1_000L,
        )
        assertEquals(0, result.steps)
        assertEquals(12_000L, result.lastSensorValue)
    }

    @Test
    fun incrementsWithinSameDay() {
        val existing = DailyStepEntity("2026-11-23", steps = 250, lastSensorValue = 12_250L, updatedAtMs = 1_000L)
        val result = StepDeltaCalculator.applySensorReading(
            todayDate = "2026-11-23",
            newRawCounter = 12_400L,
            existingToday = existing,
            latestOverall = existing,
            nowMs = 2_000L,
        )
        assertEquals(400, result.steps)
        assertEquals(12_400L, result.lastSensorValue)
    }

    @Test
    fun handlesRebootCounterResetMidDay() {
        val existing = DailyStepEntity("2026-11-23", steps = 1_500, lastSensorValue = 40_000L, updatedAtMs = 1_000L)
        val result = StepDeltaCalculator.applySensorReading(
            todayDate = "2026-11-23",
            newRawCounter = 320L,
            existingToday = existing,
            latestOverall = existing,
            nowMs = 5_000L,
        )
        assertEquals(1_820, result.steps)
        assertEquals(320L, result.lastSensorValue)
    }

    @Test
    fun handlesMidnightRolloverWithinShortGapAndSameBoot() {
        val bootCount = 14L
        val yesterday = DailyStepEntity("2026-11-22", steps = 8_200, lastSensorValue = 50_000L, updatedAtMs = 1_000L)
        val result = StepDeltaCalculator.applySensorReading(
            todayDate = "2026-11-23",
            newRawCounter = 50_075L,
            existingToday = null,
            latestOverall = yesterday,
            nowMs = 1_000L + 10 * 60_000L,
            previousBootCount = bootCount,
            currentBootCount = bootCount,
        )
        assertEquals("2026-11-23", result.date)
        assertEquals(75, result.steps)
        assertEquals(50_075L, result.lastSensorValue)
    }

    @Test
    fun rejectsMidnightCarryOnLongGapDifferentBootOrSkippedDay() {
        val bootCount = 14L
        val yesterday = DailyStepEntity("2026-11-22", steps = 8_200, lastSensorValue = 50_000L, updatedAtMs = 1_000L)

        // Gap > 15 minutes
        val longGap = StepDeltaCalculator.applySensorReading(
            todayDate = "2026-11-23",
            newRawCounter = 50_300L,
            existingToday = null,
            latestOverall = yesterday,
            nowMs = 1_000L + StepDeltaCalculator.MIDNIGHT_CARRY_MAX_GAP_MS + 1L,
            previousBootCount = bootCount,
            currentBootCount = bootCount,
        )
        assertEquals(0, longGap.steps)

        // Different monotonic boot count
        val rebooted = StepDeltaCalculator.applySensorReading(
            todayDate = "2026-11-23",
            newRawCounter = 50_300L,
            existingToday = null,
            latestOverall = yesterday,
            nowMs = 2_000L,
            previousBootCount = bootCount,
            currentBootCount = bootCount + 1L,
        )
        assertEquals(0, rebooted.steps)

        // Missing previous boot count when current boot count is tracked (e.g., first reading after upgrade or sign-out)
        val unknownPrevBoot = StepDeltaCalculator.applySensorReading(
            todayDate = "2026-11-23",
            newRawCounter = 50_300L,
            existingToday = null,
            latestOverall = yesterday,
            nowMs = 2_000L,
            previousBootCount = null,
            currentBootCount = bootCount,
        )
        assertEquals(0, unknownPrevBoot.steps)

        // Older than yesterday (2 days ago)
        val twoDaysAgo = DailyStepEntity("2026-11-21", steps = 4_000, lastSensorValue = 50_000L, updatedAtMs = 1_000L)
        val skippedDay = StepDeltaCalculator.applySensorReading(
            todayDate = "2026-11-23",
            newRawCounter = 50_050L,
            existingToday = null,
            latestOverall = twoDaysAgo,
            nowMs = 2_000L,
            previousBootCount = bootCount,
            currentBootCount = bootCount,
        )
        assertEquals(0, skippedDay.steps)
    }

    @Test
    fun reanchorAfterSignOutPreservesStepsAndDropsSignedOutGap() {
        val existing = DailyStepEntity("2026-11-23", steps = 2_000, lastSensorValue = 10_000L, updatedAtMs = 1_000L)
        val reanchored = StepDeltaCalculator.applySensorReading(
            todayDate = "2026-11-23",
            newRawCounter = 13_500L,
            existingToday = existing,
            latestOverall = existing,
            nowMs = 50_000L,
            reanchorBaseline = true,
        )
        assertEquals(2_000, reanchored.steps)
        assertEquals(13_500L, reanchored.lastSensorValue)

        // Subsequent reading after re-anchor counts normally from 13_500.
        val next = StepDeltaCalculator.applySensorReading(
            todayDate = "2026-11-23",
            newRawCounter = 13_620L,
            existingToday = reanchored,
            latestOverall = reanchored,
            nowMs = 60_000L,
        )
        assertEquals(2_120, next.steps)
    }

    @Test
    fun midDayRebootDetectedByBootCountEvenWhenCounterExceedsOldBaseline() {
        val boot1 = 14L
        val boot2 = 15L
        val existing = DailyStepEntity("2026-11-23", steps = 500, lastSensorValue = 200L, updatedAtMs = 1_000L)
        val afterReboot = StepDeltaCalculator.applySensorReading(
            todayDate = "2026-11-23",
            newRawCounter = 350L,
            existingToday = existing,
            latestOverall = existing,
            nowMs = 5_000L,
            previousBootCount = boot1,
            currentBootCount = boot2,
        )
        assertEquals(850, afterReboot.steps)
        assertEquals(350L, afterReboot.lastSensorValue)
    }

    @Test
    fun wallClockShiftsForwardAndBackwardWithUnchangedBootCountNeverAddRawHardwareCounter() {
        val zone = ZoneId.of("Asia/Ho_Chi_Minh")
        val day = LocalDate.of(2026, 12, 18)
        val t0645 = day.atTime(6, 45).atZone(zone).toInstant().toEpochMilli()
        val t1400 = day.atTime(14, 0).atZone(zone).toInstant().toEpochMilli()
        val t2220 = day.atTime(22, 20).atZone(zone).toInstant().toEpochMilli()
        val t0900 = day.atTime(9, 0).atZone(zone).toInstant().toEpochMilli()
        val bootCount = 21L

        assertTrue(StepDeltaCalculator.isSameBoot(bootCount, bootCount))

        val initial = StepDeltaCalculator.applySensorReading(
            todayDate = day.toString(),
            newRawCounter = 45_000L,
            existingToday = null,
            latestOverall = null,
            nowMs = t0645,
            previousBootCount = bootCount,
            currentBootCount = bootCount,
        )
        assertEquals(0, initial.steps)

        // Forward +7h15m shift (06:45 -> 14:00) on same boot must add only true delta (180), never 45_180.
        val afternoon = StepDeltaCalculator.applySensorReading(
            todayDate = day.toString(),
            newRawCounter = 45_180L,
            existingToday = initial,
            latestOverall = initial,
            nowMs = t1400,
            previousBootCount = bootCount,
            currentBootCount = bootCount,
        )
        assertEquals(180, afternoon.steps)
        assertEquals(45_180L, afternoon.lastSensorValue)

        // Forward +8h20m shift (14:00 -> 22:20) on same boot adds only true delta (220).
        val evening = StepDeltaCalculator.applySensorReading(
            todayDate = day.toString(),
            newRawCounter = 45_400L,
            existingToday = afternoon,
            latestOverall = afternoon,
            nowMs = t2220,
            previousBootCount = bootCount,
            currentBootCount = bootCount,
        )
        assertEquals(400, evening.steps)
        assertEquals(45_400L, evening.lastSensorValue)

        // Backward -13h20m shift (22:20 -> 09:00) on same boot adds only true delta (55).
        val rolledBack = StepDeltaCalculator.applySensorReading(
            todayDate = day.toString(),
            newRawCounter = 45_455L,
            existingToday = evening,
            latestOverall = evening,
            nowMs = t0900,
            previousBootCount = bootCount,
            currentBootCount = bootCount,
        )
        assertEquals(455, rolledBack.steps)
        assertEquals(45_455L, rolledBack.lastSensorValue)
    }

    @Test
    fun unavailableBootCountFallsBackCleanlyWithoutSpuriousReboot() {
        assertTrue(StepDeltaCalculator.isSameBoot(0L, 0L))
        assertTrue(StepDeltaCalculator.isSameBoot(-1L, -1L))
        assertTrue(StepDeltaCalculator.isSameBoot(null, -1L))
        assertFalse(StepDeltaCalculator.isSameBoot(5L, -1L))
        assertFalse(StepDeltaCalculator.isSameBoot(-1L, 5L))
        assertFalse(StepDeltaCalculator.isSameBoot(5L, 6L))

        val existing = DailyStepEntity("2026-12-18", steps = 1_200, lastSensorValue = 30_000L, updatedAtMs = 1_000L)

        // When boot count becomes unavailable (-1L), monotonic increment must NOT add raw 30_100.
        val degraded = StepDeltaCalculator.applySensorReading(
            todayDate = "2026-12-18",
            newRawCounter = 30_100L,
            existingToday = existing,
            latestOverall = existing,
            nowMs = 2_000L,
            previousBootCount = 5L,
            currentBootCount = -1L,
        )
        assertEquals(1_300, degraded.steps)
        assertEquals(30_100L, degraded.lastSensorValue)

        // If the hardware counter drops while boot count is unavailable (-1L), counter-reset fallback still applies.
        val counterReset = StepDeltaCalculator.applySensorReading(
            todayDate = "2026-12-18",
            newRawCounter = 90L,
            existingToday = degraded,
            latestOverall = degraded,
            nowMs = 3_000L,
            previousBootCount = -1L,
            currentBootCount = -1L,
        )
        assertEquals(1_390, counterReset.steps)
        assertEquals(90L, counterReset.lastSensorValue)
    }
}
