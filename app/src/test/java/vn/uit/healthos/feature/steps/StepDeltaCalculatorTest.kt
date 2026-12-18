package vn.uit.healthos.feature.steps

import org.junit.Assert.assertEquals
import org.junit.Test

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
        val boot = 1_700_000_000_000L
        val yesterday = DailyStepEntity("2026-11-22", steps = 8_200, lastSensorValue = 50_000L, updatedAtMs = 1_000L)
        val result = StepDeltaCalculator.applySensorReading(
            todayDate = "2026-11-23",
            newRawCounter = 50_075L,
            existingToday = null,
            latestOverall = yesterday,
            nowMs = 1_000L + 10 * 60_000L,
            previousBootEpochMs = boot,
            currentBootEpochMs = boot + 5_000L,
        )
        assertEquals("2026-11-23", result.date)
        assertEquals(75, result.steps)
        assertEquals(50_075L, result.lastSensorValue)
    }

    @Test
    fun rejectsMidnightCarryOnLongGapDifferentBootOrSkippedDay() {
        val boot = 1_700_000_000_000L
        val yesterday = DailyStepEntity("2026-11-22", steps = 8_200, lastSensorValue = 50_000L, updatedAtMs = 1_000L)

        // Gap > 15 minutes
        val longGap = StepDeltaCalculator.applySensorReading(
            todayDate = "2026-11-23",
            newRawCounter = 50_300L,
            existingToday = null,
            latestOverall = yesterday,
            nowMs = 1_000L + StepDeltaCalculator.MIDNIGHT_CARRY_MAX_GAP_MS + 1L,
            previousBootEpochMs = boot,
            currentBootEpochMs = boot,
        )
        assertEquals(0, longGap.steps)

        // Different boot epoch
        val rebooted = StepDeltaCalculator.applySensorReading(
            todayDate = "2026-11-23",
            newRawCounter = 50_300L,
            existingToday = null,
            latestOverall = yesterday,
            nowMs = 2_000L,
            previousBootEpochMs = boot,
            currentBootEpochMs = boot + 600_000L,
        )
        assertEquals(0, rebooted.steps)

        // Missing previous boot epoch when current boot epoch is tracked (e.g., first reading after upgrade or sign-out)
        val unknownPrevBoot = StepDeltaCalculator.applySensorReading(
            todayDate = "2026-11-23",
            newRawCounter = 50_300L,
            existingToday = null,
            latestOverall = yesterday,
            nowMs = 2_000L,
            previousBootEpochMs = null,
            currentBootEpochMs = boot,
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
            previousBootEpochMs = boot,
            currentBootEpochMs = boot,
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
    fun midDayRebootDetectedByBootEpochEvenWhenCounterExceedsOldBaseline() {
        val boot1 = 1_700_000_000_000L
        val boot2 = boot1 + 3_600_000L
        val existing = DailyStepEntity("2026-11-23", steps = 500, lastSensorValue = 200L, updatedAtMs = 1_000L)
        val afterReboot = StepDeltaCalculator.applySensorReading(
            todayDate = "2026-11-23",
            newRawCounter = 350L,
            existingToday = existing,
            latestOverall = existing,
            nowMs = 5_000L,
            previousBootEpochMs = boot1,
            currentBootEpochMs = boot2,
        )
        assertEquals(850, afterReboot.steps)
        assertEquals(350L, afterReboot.lastSensorValue)
    }
}
