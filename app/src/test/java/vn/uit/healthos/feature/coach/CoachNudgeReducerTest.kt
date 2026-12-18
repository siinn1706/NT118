package vn.uit.healthos.feature.coach

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.uit.healthos.feature.climate.OutdoorWarning

class CoachNudgeReducerTest {

    private fun pick(moment: CoachMoment, until: Long = 10_000L, facts: CoachFacts = CoachFacts()) =
        CoachMomentPick(moment, until, facts)

    private val text: (CoachMoment, CoachFacts) -> LocalText = { m, f ->
        LocalText("t-${m.name}", "b-${m.name}-${f.waterMl}-${f.steps}", CoachAction.NONE)
    }

    private fun reply(source: String = "ai") =
        CoachNudgeResponseDto(CoachMoment.HYDRATION_GAP, "AI title", "AI body", "log_water", source, null, "disc")

    @Test fun firstPickCreatesLocalNudgeAndAsksForAi() {
        val r = CoachNudgeReducer.reduce(null, pick(CoachMoment.HYDRATION_GAP), "u1", 1_000L, text)
        assertTrue(r.momentChanged)
        assertEquals(CoachSource.LOCAL, r.nudge.source)
        assertEquals(1_000L, r.nudge.selectedAtMs)
    }

    @Test fun sameMomentAndBucketKeepsAiTextWhileMinuteDriftingFieldsChange() {
        val initialFacts = CoachFacts(waterMl = 250, minutesSinceWater = 120, eventKind = EventKind.EXAM, eventStartsInMin = 60, steps = 1_100)
        val first = CoachNudgeReducer.reduce(null, pick(CoachMoment.HYDRATION_GAP, facts = initialFacts), "u1", 1_000L, text).nudge
        val upgraded = CoachNudgeReducer.applyAi(first, first.fingerprint, "u1", reply())!!
        val driftedFacts = CoachFacts(waterMl = 350, minutesSinceWater = 145, eventKind = EventKind.EXAM, eventStartsInMin = 35, steps = 1_850)
        val next = CoachNudgeReducer.reduce(
            upgraded, pick(CoachMoment.HYDRATION_GAP, 20_000L, driftedFacts), "u1", 2_000L, text,
        )
        assertFalse(next.momentChanged)
        assertEquals("AI title", next.nudge.title)
        assertEquals(CoachSource.AI, next.nudge.source)
        assertEquals(20_000L, next.nudge.validUntilMs)
        assertEquals(first.fingerprint, next.nudge.fingerprint)
        assertEquals(2_000L, next.nudge.computedAtMs)
        assertEquals(145, next.nudge.facts.minutesSinceWater)
    }

    @Test fun materialBucketChangeRefreshesLocalTextAndRotatesFingerprintForAiUpgrade() {
        val first = CoachNudgeReducer.reduce(
            null,
            pick(CoachMoment.HYDRATION_GAP, facts = CoachFacts(waterMl = 0, minutesSinceWater = 120)),
            "u1",
            1_000L,
            text,
        ).nudge
        val upgraded = CoachNudgeReducer.applyAi(first, first.fingerprint, "u1", reply())!!

        val next = CoachNudgeReducer.reduce(
            upgraded,
            pick(CoachMoment.HYDRATION_GAP, facts = CoachFacts(waterMl = 250, minutesSinceWater = 121)),
            "u1",
            2_000L,
            text,
        )
        assertTrue(next.momentChanged)
        assertEquals(CoachSource.LOCAL, next.nudge.source)
        assertEquals("b-HYDRATION_GAP-250-null", next.nudge.body)
        assertEquals(2_000L, next.nudge.selectedAtMs)
        assertNotEquals(first.fingerprint, next.nudge.fingerprint)
    }

    @Test fun bucketedMaterialFactsCoverAllNonDriftingDimensions() {
        val base = CoachFacts(
            waterMl = 250,
            kcalLeft = 500,
            steps = 2_000,
            mealsLogged = listOf(MealSlot.BREAKFAST),
            indoorOnly = false,
            outdoorWarning = OutdoorWarning.NONE,
            eventKind = EventKind.CLASS,
            minutesSinceWater = 120,
            eventStartsInMin = 60,
        )
        // Only minute-drifting fields differ -> same bucket
        assertEquals(
            CoachNudgeReducer.materialFactsBucket(base),
            CoachNudgeReducer.materialFactsBucket(base.copy(minutesSinceWater = 180, eventStartsInMin = 30)),
        )
        // Crossing any coarse bucket changes digest
        assertNotEquals(CoachNudgeReducer.materialFactsBucket(base), CoachNudgeReducer.materialFactsBucket(base.copy(waterMl = 500)))
        assertNotEquals(CoachNudgeReducer.materialFactsBucket(base), CoachNudgeReducer.materialFactsBucket(base.copy(kcalLeft = 400)))
        assertNotEquals(CoachNudgeReducer.materialFactsBucket(base), CoachNudgeReducer.materialFactsBucket(base.copy(steps = 3_000)))
        assertNotEquals(CoachNudgeReducer.materialFactsBucket(base), CoachNudgeReducer.materialFactsBucket(base.copy(mealsLogged = listOf(MealSlot.BREAKFAST, MealSlot.LUNCH))))
        assertNotEquals(CoachNudgeReducer.materialFactsBucket(base), CoachNudgeReducer.materialFactsBucket(base.copy(indoorOnly = true)))
        assertNotEquals(CoachNudgeReducer.materialFactsBucket(base), CoachNudgeReducer.materialFactsBucket(base.copy(outdoorWarning = OutdoorWarning.HIGH_AQI)))
        assertNotEquals(CoachNudgeReducer.materialFactsBucket(base), CoachNudgeReducer.materialFactsBucket(base.copy(eventKind = EventKind.EXAM)))
    }

    @Test fun clockRollbackStartsNewSelection() {
        val first = CoachNudgeReducer.reduce(null, pick(CoachMoment.HYDRATION_GAP, until = 50_000L), "u1", 10_000L, text).nudge
        val rolledBack = CoachNudgeReducer.reduce(first, pick(CoachMoment.HYDRATION_GAP, until = 20_000L), "u1", 5_000L, text)
        assertTrue(rolledBack.momentChanged)
        assertEquals(5_000L, rolledBack.nudge.selectedAtMs)
    }

    @Test fun differentMomentStartsNewSelection() {
        val first = CoachNudgeReducer.reduce(null, pick(CoachMoment.HYDRATION_GAP), "u1", 1_000L, text).nudge
        val next = CoachNudgeReducer.reduce(first, pick(CoachMoment.MEAL_LUNCH), "u1", 2_000L, text)
        assertTrue(next.momentChanged)
        assertEquals(2_000L, next.nudge.selectedAtMs)
    }

    @Test fun otherAccountsNudgeIsNeverContinued() {
        val first = CoachNudgeReducer.reduce(null, pick(CoachMoment.HYDRATION_GAP), "u1", 1_000L, text).nudge
        val next = CoachNudgeReducer.reduce(first, pick(CoachMoment.HYDRATION_GAP), "u2", 2_000L, text)
        assertTrue(next.momentChanged)
        assertEquals("u2", next.nudge.ownerUserId)
    }

    @Test fun expiredNudgeStartsNewSelectionEvenForSameMoment() {
        val first = CoachNudgeReducer.reduce(null, pick(CoachMoment.STEADY, until = 5_000L), "u1", 1_000L, text).nudge
        val next = CoachNudgeReducer.reduce(first, pick(CoachMoment.STEADY), "u1", 9_000L, text)
        assertTrue(next.momentChanged)
    }

    @Test fun lateAiReplyForOldSelectionIsDropped() {
        val first = CoachNudgeReducer.reduce(null, pick(CoachMoment.HYDRATION_GAP), "u1", 1_000L, text).nudge
        val moved = CoachNudgeReducer.reduce(first, pick(CoachMoment.MEAL_LUNCH), "u1", 2_000L, text).nudge
        assertNull(CoachNudgeReducer.applyAi(moved, first.fingerprint, "u1", reply()))
    }

    @Test fun aiReplyForAnotherUserIsDropped() {
        val first = CoachNudgeReducer.reduce(null, pick(CoachMoment.HYDRATION_GAP), "u1", 1_000L, text).nudge
        assertNull(CoachNudgeReducer.applyAi(first, first.fingerprint, "u2", reply()))
        assertNull(CoachNudgeReducer.applyAi(null, first.fingerprint, "u1", reply()))
    }

    @Test fun ruleReplyIsMarkedAsRule() {
        val first = CoachNudgeReducer.reduce(null, pick(CoachMoment.HYDRATION_GAP), "u1", 1_000L, text).nudge
        val applied = CoachNudgeReducer.applyAi(first, first.fingerprint, "u1", reply("rule"))
        assertNotNull(applied)
        assertEquals(CoachSource.RULE, applied!!.source)
        assertEquals(CoachAction.LOG_WATER, applied.action)
    }

    @Test fun steadyMomentDoesNotAskForAi() {
        assertFalse(CoachNudgeReducer.wantsAi(CoachMoment.STEADY))
        assertTrue(CoachNudgeReducer.wantsAi(CoachMoment.DAY_RECAP))
    }
}
