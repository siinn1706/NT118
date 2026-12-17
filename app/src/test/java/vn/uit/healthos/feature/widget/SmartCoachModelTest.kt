package vn.uit.healthos.feature.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.uit.healthos.feature.coach.CoachAction
import vn.uit.healthos.feature.coach.CoachFacts
import vn.uit.healthos.feature.coach.CoachMoment
import vn.uit.healthos.feature.coach.CoachNudge
import vn.uit.healthos.feature.coach.CoachSource
import vn.uit.healthos.feature.coach.EventKind

class SmartCoachModelTest {

    private fun nudge(validUntil: Long = 10_000L, facts: CoachFacts = CoachFacts(), computedAt: Long = 1_000L) = CoachNudge(
        moment = CoachMoment.PRE_EVENT_FUEL, title = "t", body = "b", action = CoachAction.LOG_MEAL,
        source = CoachSource.LOCAL, validUntilMs = validUntil, facts = facts, selectedAtMs = 1_000L,
        ownerUserId = "u", computedAtMs = computedAt,
    )

    @Test fun everyMomentHasATheme() {
        CoachMoment.entries.forEach { SmartCoachModel.themeOf(it) }
        assertEquals(CoachTheme.WATER, SmartCoachModel.themeOf(CoachMoment.HYDRATION_GAP))
        assertEquals(CoachTheme.SLEEP, SmartCoachModel.themeOf(CoachMoment.BEDTIME_WINDDOWN))
    }

    @Test fun expiredNudgeIsNotFresh() {
        assertTrue(SmartCoachModel.isFresh(nudge(), 9_999L))
        assertTrue(SmartCoachModel.isFresh(nudge(), 10_000L))
        assertFalse(SmartCoachModel.isFresh(nudge(), 10_001L))
        assertFalse(SmartCoachModel.isFresh(null, 0L))
    }

    @Test fun eventStartCountsFromWhenTheFactsWereRead() {
        val n = nudge(facts = CoachFacts(eventKind = EventKind.CLASS, eventStartsInMin = 45), computedAt = 60_000L)
        assertEquals(60_000L + 45 * 60_000L, SmartCoachModel.eventStartMs(n))
        assertNull(SmartCoachModel.eventStartMs(nudge()))
    }

    @Test fun eventChipHidesOnceTheEventHasStarted() {
        val n = nudge(facts = CoachFacts(eventKind = EventKind.EXAM, eventStartsInMin = 30), computedAt = 0L)
        assertTrue(SmartCoachModel.showsEvent(n, 29 * 60_000L))
        assertFalse(SmartCoachModel.showsEvent(n, 31 * 60_000L))
        assertFalse(SmartCoachModel.showsEvent(nudge(), 0L))
    }
}
