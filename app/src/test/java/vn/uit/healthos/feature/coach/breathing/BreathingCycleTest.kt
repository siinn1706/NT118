package vn.uit.healthos.feature.coach.breathing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BreathingCycleTest {

    @Test
    fun calm478TransitionsCleanlyThroughThreeCyclesAndCompletesAt57Seconds() {
        val start = BreathingCycle.frameAt(0L, BreathingMode.CALM_478)
        assertEquals(BreathingPhase.INHALE, start.phase)
        assertEquals(4, start.phaseRemainingSec)
        assertEquals(57, start.totalRemainingSec)
        assertEquals(BreathingCycle.MIN_ORB_SCALE, start.orbScale, 0.001f)
        assertFalse(start.completed)

        val midInhale = BreathingCycle.frameAt(2_000L, BreathingMode.CALM_478)
        assertEquals(BreathingPhase.INHALE, midInhale.phase)
        assertEquals(2, midInhale.phaseRemainingSec)
        assertEquals(0.90f, midInhale.orbScale, 0.01f)

        val holdStart = BreathingCycle.frameAt(4_000L, BreathingMode.CALM_478)
        assertEquals(BreathingPhase.HOLD, holdStart.phase)
        assertEquals(7, holdStart.phaseRemainingSec)
        assertEquals(53, holdStart.totalRemainingSec)
        assertEquals(BreathingCycle.MAX_ORB_SCALE, holdStart.orbScale, 0.001f)

        val exhaleStart = BreathingCycle.frameAt(11_000L, BreathingMode.CALM_478)
        assertEquals(BreathingPhase.EXHALE, exhaleStart.phase)
        assertEquals(8, exhaleStart.phaseRemainingSec)
        assertEquals(46, exhaleStart.totalRemainingSec)
        assertEquals(BreathingCycle.MAX_ORB_SCALE, exhaleStart.orbScale, 0.001f)

        val secondCycle = BreathingCycle.frameAt(19_000L, BreathingMode.CALM_478)
        assertEquals(BreathingPhase.INHALE, secondCycle.phase)
        assertEquals(1, secondCycle.cycleIndex)
        assertEquals(4, secondCycle.phaseRemainingSec)
        assertEquals(38, secondCycle.totalRemainingSec)

        val justBeforeEnd = BreathingCycle.frameAt(56_999L, BreathingMode.CALM_478)
        assertEquals(BreathingPhase.EXHALE, justBeforeEnd.phase)
        assertEquals(1, justBeforeEnd.phaseRemainingSec)
        assertEquals(1, justBeforeEnd.totalRemainingSec)
        assertFalse(justBeforeEnd.completed)

        val doneAt57 = BreathingCycle.frameAt(57_000L, BreathingMode.CALM_478)
        assertTrue(doneAt57.completed)
        assertEquals(0, doneAt57.phaseRemainingSec)
        assertEquals(0, doneAt57.totalRemainingSec)
        assertEquals(1f, doneAt57.totalProgress, 0.0001f)

        val doneAt60 = BreathingCycle.frameAt(60_000L, BreathingMode.CALM_478)
        assertTrue(doneAt60.completed)
        assertEquals(0, doneAt60.totalRemainingSec)
    }

    @Test
    fun box4444TransitionsThroughFourPhasesAndCompletesAt60Seconds() {
        val inhale = BreathingCycle.frameAt(0L, BreathingMode.BOX_4444)
        assertEquals(BreathingPhase.INHALE, inhale.phase)
        assertEquals(4, inhale.phaseRemainingSec)
        assertEquals(60, inhale.totalRemainingSec)

        val hold = BreathingCycle.frameAt(4_000L, BreathingMode.BOX_4444)
        assertEquals(BreathingPhase.HOLD, hold.phase)
        assertEquals(4, hold.phaseRemainingSec)
        assertEquals(BreathingCycle.MAX_ORB_SCALE, hold.orbScale, 0.001f)

        val exhale = BreathingCycle.frameAt(8_000L, BreathingMode.BOX_4444)
        assertEquals(BreathingPhase.EXHALE, exhale.phase)
        assertEquals(4, exhale.phaseRemainingSec)

        val rest = BreathingCycle.frameAt(12_000L, BreathingMode.BOX_4444)
        assertEquals(BreathingPhase.REST, rest.phase)
        assertEquals(4, rest.phaseRemainingSec)
        assertEquals(BreathingCycle.MIN_ORB_SCALE, rest.orbScale, 0.001f)

        val secondCycle = BreathingCycle.frameAt(16_000L, BreathingMode.BOX_4444)
        assertEquals(BreathingPhase.INHALE, secondCycle.phase)
        assertEquals(1, secondCycle.cycleIndex)
        assertEquals(44, secondCycle.totalRemainingSec)

        val finalExhale = BreathingCycle.frameAt(56_000L, BreathingMode.BOX_4444)
        assertEquals(BreathingPhase.EXHALE, finalExhale.phase)
        assertEquals(4, finalExhale.phaseRemainingSec)
        assertEquals(4, finalExhale.totalRemainingSec)
        assertFalse(finalExhale.completed)

        val justBeforeEnd = BreathingCycle.frameAt(59_999L, BreathingMode.BOX_4444)
        assertEquals(BreathingPhase.EXHALE, justBeforeEnd.phase)
        assertEquals(1, justBeforeEnd.phaseRemainingSec)
        assertEquals(1, justBeforeEnd.totalRemainingSec)
        assertFalse(justBeforeEnd.completed)

        val completed = BreathingCycle.frameAt(60_000L, BreathingMode.BOX_4444)
        assertTrue(completed.completed)
        assertEquals(0, completed.phaseRemainingSec)
        assertEquals(0, completed.totalRemainingSec)
        assertEquals(1f, completed.totalProgress, 0.0001f)
    }

    @Test
    fun orbScaleRemainsSmoothAndWithinBoundsAcrossEntireSession() {
        for (mode in BreathingMode.entries) {
            var prevScale: Float? = null
            var prevPhase: BreathingPhase? = null
            for (ms in -500L..65_000L step 250L) {
                val frame = BreathingCycle.frameAt(ms, mode)
                assertTrue(
                    "orbScale=${frame.orbScale} out of bounds at ${ms}ms for $mode",
                    frame.orbScale in BreathingCycle.MIN_ORB_SCALE..BreathingCycle.MAX_ORB_SCALE,
                )
                if (!frame.completed && prevPhase == frame.phase && prevScale != null) {
                    when (frame.phase) {
                        BreathingPhase.INHALE -> assertTrue(frame.orbScale >= prevScale - 0.0001f)
                        BreathingPhase.EXHALE -> assertTrue(frame.orbScale <= prevScale + 0.0001f)
                        BreathingPhase.HOLD -> assertEquals(BreathingCycle.MAX_ORB_SCALE, frame.orbScale, 0.0001f)
                        BreathingPhase.REST -> assertEquals(BreathingCycle.MIN_ORB_SCALE, frame.orbScale, 0.0001f)
                    }
                }
                prevScale = frame.orbScale
                prevPhase = if (frame.completed) null else frame.phase
            }
        }
    }

    @Test
    fun reducedMotionLocksOrbScaleToOneWhileKeepingCountdownAndProgressActive() {
        for (mode in BreathingMode.entries) {
            for (ms in listOf(0L, 2_000L, 5_000L, 12_500L, 30_000L, mode.totalDurationMs)) {
                val frame = BreathingCycle.frameAt(ms, mode, reducedMotion = true)
                assertEquals(BreathingCycle.REDUCED_MOTION_ORB_SCALE, frame.orbScale, 0.0001f)
            }
        }
        val mid = BreathingCycle.frameAt(30_000L, BreathingMode.BOX_4444, reducedMotion = true)
        assertEquals(30, mid.totalRemainingSec)
        assertEquals(0.5f, mid.totalProgress, 0.01f)
        assertFalse(mid.completed)
    }

    @Test
    fun breathingModeWireRoundTrips() {
        BreathingMode.entries.forEach { mode ->
            assertEquals(mode, BreathingMode.fromWire(mode.wire))
        }
        assertNull(BreathingMode.fromWire("unknown"))
        assertNull(BreathingMode.fromWire(null))
    }
}
