package vn.uit.healthos.feature.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.uit.healthos.core.data.session.AppPreferences
import vn.uit.healthos.feature.home.CachedDashboard
import vn.uit.healthos.feature.home.DashboardGoalDto
import vn.uit.healthos.feature.home.DashboardSummaryDto
import vn.uit.healthos.feature.home.ExtendedVitalPointDto
import vn.uit.healthos.feature.home.TodayMetrics
import vn.uit.healthos.feature.home.VitalLevel
import vn.uit.healthos.feature.home.vitalLevelOf
import java.time.LocalDate
import java.time.ZoneId

class TodayMetricsTest {

    private val zone = ZoneId.of("Asia/Ho_Chi_Minh")
    private val today = LocalDate.of(2026, 11, 24)
    private val todayNoonMs = today.atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
    private val yesterdayNoonMs = today.minusDays(1).atTime(12, 0).atZone(zone).toInstant().toEpochMilli()

    private fun dashboard(
        updatedAtMs: Long,
        steps: Double? = null,
        stepTarget: Double? = null,
        calories: Double? = null,
        calorieTarget: Double? = null,
        water: Double? = null,
        vitals: List<ExtendedVitalPointDto> = emptyList(),
    ) = CachedDashboard(
        summary = DashboardSummaryDto(
            goals = listOf(
                DashboardGoalDto(id = "s", key = "steps", current = steps, target = stepTarget),
                DashboardGoalDto(id = "c", key = "calories", current = calories, target = calorieTarget),
                DashboardGoalDto(id = "w", key = "water", current = water, target = 2000.0),
            ),
        ),
        exercises = emptyList(),
        vitals = vitals,
        updatedAtMs = updatedAtMs,
    )

    private fun compute(
        cached: CachedDashboard?,
        localSteps: Int = 0,
        localWater: Int = 0,
        prefs: AppPreferences = AppPreferences(),
        hydrationTargetMl: Int = 2400,
    ) = TodayMetrics.compute(
        cached = cached,
        today = today,
        localStepsToday = localSteps,
        localHydrationMl = localWater,
        prefs = prefs,
        hydrationTargetMl = hydrationTargetMl,
        zone = zone,
    )

    @Test
    fun noDataGivesEmptyScoreAndPreferenceGoals() {
        val metrics = compute(cached = null)

        assertEquals(0, metrics.stepsToday)
        assertEquals(AppPreferences().stepGoal, metrics.stepGoal)
        assertNull(metrics.caloriesIn)
        assertNull(metrics.calorieTarget)
        assertNull(metrics.vitalScore)
    }

    @Test
    fun localCountersWinWhileAheadOfTheServer() {
        val cached = dashboard(updatedAtMs = todayNoonMs, steps = 3000.0, stepTarget = 10000.0, water = 500.0)

        val metrics = compute(cached, localSteps = 4200, localWater = 750)

        assertEquals(4200, metrics.stepsToday)
        assertEquals(10000, metrics.stepGoal)
        assertEquals(750, metrics.hydrationMl)
    }

    @Test
    fun serverTotalsWinWhenAheadOfThePhone() {
        val cached = dashboard(updatedAtMs = todayNoonMs, steps = 9000.0, water = 1500.0)

        val metrics = compute(cached, localSteps = 4200, localWater = 250)

        assertEquals(9000, metrics.stepsToday)
        assertEquals(1500, metrics.hydrationMl)
    }

    @Test
    fun yesterdaysDashboardKeepsTargetsButDropsItsTotals() {
        val cached = dashboard(
            updatedAtMs = yesterdayNoonMs,
            steps = 9000.0,
            stepTarget = 12000.0,
            calories = 1800.0,
            calorieTarget = 2100.0,
            water = 1500.0,
        )

        val metrics = compute(cached, localSteps = 120)

        assertEquals(120, metrics.stepsToday)
        assertEquals(12000, metrics.stepGoal)
        assertNull(metrics.caloriesIn)
        assertEquals(2100, metrics.calorieTarget)
        assertEquals(0, metrics.hydrationMl)
    }

    @Test
    fun userCalorieTargetOverridesTheServerOne() {
        val cached = dashboard(updatedAtMs = todayNoonMs, calories = 1000.0, calorieTarget = 2100.0)

        val metrics = compute(cached, prefs = AppPreferences(dailyCalorieTarget = 1800))

        assertEquals(1800, metrics.calorieTarget)
        assertEquals(1000.0, metrics.caloriesIn!!, 0.0)
    }

    @Test
    fun heartRateFallsBackToTheLatestVitalReading() {
        val cached = dashboard(
            updatedAtMs = todayNoonMs,
            vitals = listOf(
                ExtendedVitalPointDto(date = "2026-11-22", heartRate = 64.0),
                ExtendedVitalPointDto(date = "2026-11-23", heartRate = 71.0),
                ExtendedVitalPointDto(date = "2026-11-24"),
            ),
        )

        val metrics = compute(cached)

        assertEquals(71.0, metrics.restingHeartRate!!, 0.0)
    }

    @Test
    fun scoreUsesTheSharedHydrationTarget() {
        // Steps at their goal, so only the water share moves the score (steps 0.35, water 0.25).
        val goal = AppPreferences().stepGoal
        val full = compute(cached = null, localSteps = goal, localWater = 2400, hydrationTargetMl = 2400)
        val half = compute(cached = null, localSteps = goal, localWater = 1200, hydrationTargetMl = 2400)

        assertEquals(2400, full.hydrationTargetMl)
        assertNotNull(full.vitalScore)
        assertEquals(1f, full.vitalScore!!, 0.0001f)
        assertEquals(((0.35 + 0.5 * 0.25) / 0.60).toFloat(), half.vitalScore!!, 0.0001f)
    }

    @Test
    fun levelThresholdsMatchTheHomeOrb() {
        assertEquals(VitalLevel.GOOD, vitalLevelOf(0.7f))
        assertEquals(VitalLevel.WATCH, vitalLevelOf(0.69f))
        assertEquals(VitalLevel.WATCH, vitalLevelOf(0.5f))
        assertEquals(VitalLevel.ALERT, vitalLevelOf(0.49f))
    }

    @Test
    fun localPpgHeartRateMergesWithoutRevivingYesterdaysDashboardTotals() {
        val yesterday = dashboard(
            updatedAtMs = yesterdayNoonMs,
            steps = 9000.0,
            calories = 2100.0,
            water = 1800.0,
            vitals = listOf(ExtendedVitalPointDto(date = "2026-11-23", heartRate = 65.0)),
        )
        val morningPpgMs = today.atTime(7, 0).atZone(zone).toInstant().toEpochMilli()

        val metrics = TodayMetrics.compute(
            cached = yesterday,
            today = today,
            localStepsToday = 0,
            localHydrationMl = 0,
            prefs = AppPreferences(),
            hydrationTargetMl = 2400,
            zone = zone,
            localHeartRateBpm = 74.0,
            localHeartRateMeasuredAtMs = morningPpgMs,
        )

        assertEquals(74.0, metrics.restingHeartRate!!, 0.0)
        assertEquals(0, metrics.stepsToday)
        assertNull(metrics.caloriesIn)
        assertEquals(0, metrics.hydrationMl)
    }

    @Test
    fun fresherServerDashboardHeartRateWinsOverOlderLocalPpg() {
        val todayRefreshed = dashboard(
            updatedAtMs = todayNoonMs,
            vitals = listOf(ExtendedVitalPointDto(date = "2026-11-24", heartRate = 68.0)),
        )
        val earlierPpgMs = today.atTime(7, 0).atZone(zone).toInstant().toEpochMilli()

        val metrics = TodayMetrics.compute(
            cached = todayRefreshed,
            today = today,
            localStepsToday = 0,
            localHydrationMl = 0,
            prefs = AppPreferences(),
            hydrationTargetMl = 2400,
            zone = zone,
            localHeartRateBpm = 76.0,
            localHeartRateMeasuredAtMs = earlierPpgMs,
        )

        assertEquals(68.0, metrics.restingHeartRate!!, 0.0)
    }

    @Test
    fun offlinePendingMealsAreIncludedInCaloriesIn() {
        val offlineOnly = TodayMetrics.compute(
            cached = null,
            today = today,
            localStepsToday = 0,
            localHydrationMl = 0,
            prefs = AppPreferences(dailyCalorieTarget = 2000),
            hydrationTargetMl = 2400,
            zone = zone,
            localPendingCalories = 650.0,
        )
        assertEquals(650.0, offlineOnly.caloriesIn!!, 0.0)

        val mergedWithServer = TodayMetrics.compute(
            cached = dashboard(updatedAtMs = todayNoonMs, calories = 900.0, calorieTarget = 2000.0),
            today = today,
            localStepsToday = 0,
            localHydrationMl = 0,
            prefs = AppPreferences(),
            hydrationTargetMl = 2400,
            zone = zone,
            localPendingCalories = 450.0,
        )
        assertEquals(1350.0, mergedWithServer.caloriesIn!!, 0.0)
    }

    @Test
    fun loggingWaterNeverLowersTheScore() {
        val stepsOnly = compute(cached = null, localSteps = 2046, hydrationTargetMl = 2150)
        val withWater = compute(cached = null, localSteps = 2046, localWater = 250, hydrationTargetMl = 2150)

        assertNotNull(stepsOnly.vitalScore)
        assertTrue(withWater.vitalScore!! > stepsOnly.vitalScore!!)
    }

    @Test
    fun walkingNeverLowersTheScore() {
        val waterOnly = compute(cached = null, localWater = 500, hydrationTargetMl = 2000)
        val withSteps = compute(cached = null, localSteps = 1000, localWater = 500, hydrationTargetMl = 2000)

        assertTrue(withSteps.vitalScore!! > waterOnly.vitalScore!!)
    }

    @Test
    fun theUsersStepGoalWinsOverTheServerTarget() {
        val cached = dashboard(updatedAtMs = todayNoonMs, steps = 3000.0, stepTarget = 10000.0, water = 0.0)

        val metrics = compute(cached = cached, prefs = AppPreferences(customStepGoal = 6000))

        assertEquals(6000, metrics.stepGoal)
    }
}
