package vn.uit.healthos.feature.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VitalScoreTest {

    @Test
    fun perfectDayReturnsOne() {
        val score = VitalScore.compute(
            steps = 10_000,
            stepGoal = 8_000,
            caloriesConsumed = 2_050.0,
            calorieTarget = 2_000,
            hydrationMl = 2_500,
            hydrationTargetMl = 2_250,
            restingHeartRateBpm = 68.0,
        )
        assertEquals(1.0f, score!!, 0.001f)
    }

    @Test
    fun emptyMetricsReturnsNoScore() {
        val score = VitalScore.compute(
            steps = null,
            stepGoal = 8_000,
            caloriesConsumed = null,
            calorieTarget = null,
            hydrationMl = null,
            hydrationTargetMl = 2_000,
            restingHeartRateBpm = null,
        )
        assertNull(score)
    }

    private fun scoreWithCalories(calories: Double?) = VitalScore.compute(
        steps = 6_000,
        stepGoal = 8_000,
        caloriesConsumed = calories,
        calorieTarget = 2_000,
        hydrationMl = 1_500,
        hydrationTargetMl = 2_000,
        restingHeartRateBpm = 70.0,
    )!!

    @Test
    fun loggingFoodBelowTheTargetNeverLowersTheScore() {
        val before = scoreWithCalories(null)
        for (kcal in listOf(100.0, 400.0, 900.0, 1_300.0, 1_700.0, 2_000.0)) {
            assertTrue("$kcal kcal", scoreWithCalories(kcal) >= before)
        }
        assertTrue(scoreWithCalories(2_000.0) > before)
    }

    @Test
    fun eatingFarOverTheTargetLowersTheScore() {
        assertTrue(scoreWithCalories(3_200.0) < scoreWithCalories(null))
    }

    @Test
    fun extremeValuesStayClampedBetweenZeroAndOne() {
        val low = VitalScore.compute(
            steps = 0,
            stepGoal = 8_000,
            caloriesConsumed = 5_000.0,
            calorieTarget = 2_000,
            hydrationMl = 0,
            hydrationTargetMl = 2_500,
            restingHeartRateBpm = 160.0,
        )
        assertEquals(0.0f, low!!, 0.001f)
    }
}
