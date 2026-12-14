package vn.uit.healthos.feature.coach

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CoachWhyTest {

    private fun nudge(moment: CoachMoment, facts: CoachFacts, computedAt: Long = 0L) = CoachNudge(
        moment = moment, title = "t", body = "b", action = CoachAction.NONE, source = CoachSource.LOCAL,
        validUntilMs = 1L, facts = facts, selectedAtMs = 0L, ownerUserId = "u", computedAtMs = computedAt,
    )

    @Test fun heatShowsTemperatureAndGap() {
        val parts = CoachWhy.of(nudge(CoachMoment.HEAT_HYDRATION, CoachFacts(apparentTempC = 33.4, minutesSinceWater = 150)))
        assertEquals(listOf(WhyPart.Temperature(33), WhyPart.WaterGap(150)), parts)
    }

    @Test fun eventStartCountsFromWhenFactsWereRead() {
        val parts = CoachWhy.of(
            nudge(CoachMoment.PRE_EVENT_FUEL, CoachFacts(eventKind = EventKind.CLASS, eventStartsInMin = 40), computedAt = 60_000L),
        )
        assertEquals(listOf<WhyPart>(WhyPart.Event(EventKind.CLASS, 60_000L + 40 * 60_000L)), parts)
    }

    @Test fun dinnerShowsKcalLeftOnlyWhenPositive() {
        assertEquals(listOf<WhyPart>(WhyPart.KcalLeft(500)), CoachWhy.of(nudge(CoachMoment.MEAL_DINNER, CoachFacts(kcalLeft = 500))))
        assertTrue(CoachWhy.of(nudge(CoachMoment.MEAL_DINNER, CoachFacts(kcalLeft = -20))).isEmpty())
    }

    @Test fun moveShowsStepsAgainstGoal() {
        assertEquals(
            listOf<WhyPart>(WhyPart.Steps(2_000, 8_000)),
            CoachWhy.of(nudge(CoachMoment.MOVE_NUDGE, CoachFacts(steps = 2_000, stepGoal = 8_000))),
        )
    }

    @Test fun momentsWithoutAReasonShowNothing() {
        assertTrue(CoachWhy.of(nudge(CoachMoment.STEADY, CoachFacts(steps = 1))).isEmpty())
        assertTrue(CoachWhy.of(nudge(CoachMoment.BEDTIME_WINDDOWN, CoachFacts())).isEmpty())
    }

    @Test fun neverMoreThanTwoParts() {
        val parts = CoachWhy.of(nudge(CoachMoment.HEAT_HYDRATION, CoachFacts(apparentTempC = 35.0, minutesSinceWater = 200)))
        assertTrue(parts.size <= CoachWhy.MAX_PARTS)
    }
}
