package vn.uit.healthos.feature.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import vn.uit.healthos.feature.coach.CoachAction
import vn.uit.healthos.feature.coach.CoachFacts
import vn.uit.healthos.feature.coach.CoachMoment
import vn.uit.healthos.feature.coach.CoachNudge
import vn.uit.healthos.feature.coach.CoachSource
import vn.uit.healthos.feature.home.TodayMetrics
import vn.uit.healthos.feature.widget.WidgetHint.Hint

class WidgetHintTest {

    private fun metrics(steps: Int = 5_000, goal: Int = 8_000, water: Int = 1_000, target: Int = 2_000) = TodayMetrics(
        stepsToday = steps, stepGoal = goal, caloriesIn = null, calorieTarget = null,
        hydrationMl = water, hydrationTargetMl = target, restingHeartRate = null, vitalScore = null,
    )

    private fun nudge(moment: CoachMoment, validUntil: Long = 10_000L) = CoachNudge(
        moment = moment, title = "Tiêu đề", body = "b", action = CoachAction.NONE, source = CoachSource.LOCAL,
        validUntilMs = validUntil, facts = CoachFacts(), selectedAtMs = 0L, ownerUserId = "u",
    )

    @Test fun hydrationUsesTheCoachOnlyForWaterMoments() {
        assertEquals(Hint.Coach("Tiêu đề"), WidgetHint.forKind(WidgetKind.HYDRATION, nudge(CoachMoment.HYDRATION_GAP), metrics(), 1L))
        assertEquals(Hint.Coach("Tiêu đề"), WidgetHint.forKind(WidgetKind.HYDRATION, nudge(CoachMoment.HEAT_HYDRATION), metrics(), 1L))
        assertEquals(Hint.WaterLeft(1_000, 4), WidgetHint.forKind(WidgetKind.HYDRATION, nudge(CoachMoment.MEAL_LUNCH), metrics(), 1L))
    }

    @Test fun hydrationShowsNothingOnceTheGoalIsReached() {
        assertNull(WidgetHint.forKind(WidgetKind.HYDRATION, null, metrics(water = 2_000), 1L))
        assertNull(WidgetHint.forKind(WidgetKind.HYDRATION, null, metrics(target = 0), 1L))
    }

    @Test fun partialCupRoundsUp() {
        assertEquals(Hint.WaterLeft(750, 3), WidgetHint.forKind(WidgetKind.HYDRATION, null, metrics(water = 1_250), 1L))
        assertEquals(Hint.WaterLeft(100, 1), WidgetHint.forKind(WidgetKind.HYDRATION, null, metrics(water = 1_900), 1L))
    }

    @Test fun stepsUseTheCoachOnlyForTheMoveMoment() {
        assertEquals(Hint.Coach("Tiêu đề"), WidgetHint.forKind(WidgetKind.STEPS, nudge(CoachMoment.MOVE_NUDGE), metrics(), 1L))
        assertEquals(Hint.StepsLeft(3_000, 25), WidgetHint.forKind(WidgetKind.STEPS, nudge(CoachMoment.HYDRATION_GAP), metrics(), 1L))
        assertNull(WidgetHint.forKind(WidgetKind.STEPS, null, metrics(steps = 9_000), 1L))
    }

    @Test fun vitalScoreAlwaysShowsTheCurrentCoachLine() {
        assertEquals(Hint.Coach("Tiêu đề"), WidgetHint.forKind(WidgetKind.VITAL_SCORE, nudge(CoachMoment.STEADY), metrics(), 1L))
        assertNull(WidgetHint.forKind(WidgetKind.VITAL_SCORE, null, metrics(), 1L))
    }

    @Test fun anExpiredNudgeIsIgnored() {
        assertNull(WidgetHint.forKind(WidgetKind.VITAL_SCORE, nudge(CoachMoment.STEADY, validUntil = 5L), metrics(), 6L))
        assertEquals(Hint.WaterLeft(1_000, 4), WidgetHint.forKind(WidgetKind.HYDRATION, nudge(CoachMoment.HYDRATION_GAP, validUntil = 5L), metrics(), 6L))
    }

    @Test fun otherWidgetsGetNoHint() {
        assertNull(WidgetHint.forKind(WidgetKind.SOS, nudge(CoachMoment.STEADY), metrics(), 1L))
    }
}
