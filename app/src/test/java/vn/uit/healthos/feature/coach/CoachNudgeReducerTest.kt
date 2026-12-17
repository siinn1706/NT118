package vn.uit.healthos.feature.coach

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoachNudgeReducerTest {

    private fun pick(moment: CoachMoment, until: Long = 10_000L, facts: CoachFacts = CoachFacts()) =
        CoachMomentPick(moment, until, facts)

    private val text: (CoachMoment, CoachFacts) -> LocalText = { m, f ->
        LocalText("t-${m.name}", "b-${m.name}-${f.waterMl}", CoachAction.NONE)
    }

    private fun reply(source: String = "ai") =
        CoachNudgeResponseDto(CoachMoment.HYDRATION_GAP, "AI title", "AI body", "log_water", source, null, "disc")

    @Test fun firstPickCreatesLocalNudgeAndAsksForAi() {
        val r = CoachNudgeReducer.reduce(null, pick(CoachMoment.HYDRATION_GAP), "u1", 1_000L, text)
        assertTrue(r.momentChanged)
        assertEquals(CoachSource.LOCAL, r.nudge.source)
        assertEquals(1_000L, r.nudge.selectedAtMs)
    }

    @Test fun sameMomentKeepsAiTextButMovesFactsAndExpiry() {
        val first = CoachNudgeReducer.reduce(null, pick(CoachMoment.HYDRATION_GAP), "u1", 1_000L, text).nudge
        val upgraded = CoachNudgeReducer.applyAi(first, first.fingerprint, "u1", reply())!!
        val next = CoachNudgeReducer.reduce(
            upgraded, pick(CoachMoment.HYDRATION_GAP, 20_000L, CoachFacts(waterMl = 250)), "u1", 2_000L, text,
        )
        assertFalse(next.momentChanged)
        assertEquals("AI title", next.nudge.title)
        assertEquals(CoachSource.AI, next.nudge.source)
        assertEquals(20_000L, next.nudge.validUntilMs)
        assertEquals(first.fingerprint, next.nudge.fingerprint)
    }

    @Test fun sameMomentRewritesLocalTextWithNewFacts() {
        val first = CoachNudgeReducer.reduce(null, pick(CoachMoment.HYDRATION_GAP), "u1", 1_000L, text).nudge
        val next = CoachNudgeReducer.reduce(
            first, pick(CoachMoment.HYDRATION_GAP, facts = CoachFacts(waterMl = 250)), "u1", 2_000L, text,
        )
        assertEquals("b-HYDRATION_GAP-250", next.nudge.body)
        assertFalse(next.momentChanged)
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
