package vn.uit.healthos.feature.coach

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CoachTickSchedulerTest {

    @Test fun timeCriticalMomentsGetExactAlarm() {
        assertTrue(CoachTickScheduler.plan(0, 600_000, CoachMoment.PRE_EVENT_FUEL).exact)
        assertTrue(CoachTickScheduler.plan(0, 600_000, CoachMoment.BEDTIME_WINDDOWN).exact)
    }

    @Test fun otherMomentsGetBatchedAlarm() {
        CoachMoment.entries
            .filter { it != CoachMoment.PRE_EVENT_FUEL && it != CoachMoment.BEDTIME_WINDDOWN }
            .forEach { assertFalse(it.name, CoachTickScheduler.plan(0, 600_000, it).exact) }
    }

    @Test fun firesAtTheBoundary() {
        assertEquals(600_000L, CoachTickScheduler.plan(0, 600_000, CoachMoment.STEADY).triggerAtMs)
    }

    @Test fun neverFiresSoonerThanTheMinimumDelay() {
        val plan = CoachTickScheduler.plan(1_000_000, 900_000, CoachMoment.STEADY)
        assertEquals(1_000_000 + CoachTickScheduler.MIN_DELAY_MS, plan.triggerAtMs)
    }
}
