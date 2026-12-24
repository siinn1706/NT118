package vn.uit.healthos.feature.ppg

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

/** Session timing rules the view model applies to every camera frame. */
class PpgViewModelTest {

    private val frameMs = 1_000.0 / 30.0

    private fun fingerSample(tMs: Double) = PpgSample(
        timestampMs = tMs.toLong(),
        value = 195.0 + 4.5 * sin(2.0 * PI * 1.2 * tMs / 1_000.0),
        spatialStdDev = 6.0,
    )

    private fun uncoveredSample(tMs: Double) =
        PpgSample(timestampMs = tMs.toLong(), value = 110.0, spatialStdDev = 45.0)

    /** Feeds frames until a terminal outcome; returns it with the timestamp at which it happened. */
    private fun runUntilTerminal(
        session: PpgMeasurementSession,
        startMs: Double,
        untilMs: Double,
        sampleAt: (Double) -> PpgSample,
    ): Pair<PpgFrameOutcome, Double>? {
        var tMs = startMs
        while (tMs < untilMs) {
            val outcome = session.onSample(sampleAt(tMs))
            if (outcome !is PpgFrameOutcome.Progress) return outcome to tMs
            tMs += frameMs
        }
        return null
    }

    @Test
    fun lateFingerPlacementDoesNotTimeOutBeforeTheMeasurementCompletes() {
        val session = PpgMeasurementSession()
        // 18 s of searching for the lens.
        assertEquals(null, runUntilTerminal(session, 0.0, 18_000.0, ::uncoveredSample))

        val (outcome, atMs) = runUntilTerminal(session, 18_000.0, 45_000.0, ::fingerSample)
            ?: error("measurement never finished")
        val completed = outcome as? PpgFrameOutcome.Completed ?: error("expected completion, got $outcome")
        assertTrue("finished at $atMs ms", atMs in 37_500.0..38_500.0)
        assertTrue("bpm ${completed.bpm}", completed.bpm in 70..74)
    }

    @Test
    fun noFingerForTheIdleTimeoutEndsTheSessionWithAPlacementError() {
        val session = PpgMeasurementSession()
        val (outcome, atMs) = runUntilTerminal(session, 0.0, 60_000.0, ::uncoveredSample)
            ?: error("session never timed out")
        assertEquals(PpgFrameOutcome.TimedOut(PpgTimeoutReason.NO_FINGER), outcome)
        assertTrue("timed out at $atMs ms", atMs >= PpgMeasurementSession.GUIDE_IDLE_TIMEOUT_SECONDS * 1_000f)
        assertTrue(atMs < PpgMeasurementSession.GUIDE_IDLE_TIMEOUT_SECONDS * 1_000f + 100f)
    }

    @Test
    fun weakSignalTimesOutOnTheMeasurementClockStartedAtFingerPlacement() {
        val session = PpgMeasurementSession()
        assertEquals(null, runUntilTerminal(session, 0.0, 10_000.0, ::uncoveredSample))
        // A covered lens without pulse never becomes GOOD.
        val flat = { tMs: Double -> PpgSample(timestampMs = tMs.toLong(), value = 190.0, spatialStdDev = 5.0) }
        val (outcome, atMs) = runUntilTerminal(session, 10_000.0, 60_000.0, flat)
            ?: error("session never timed out")
        assertEquals(PpgFrameOutcome.TimedOut(PpgTimeoutReason.WEAK_SIGNAL), outcome)
        val measured = atMs - 10_000.0
        assertTrue("timed out after $measured ms of measurement", measured in 34_900.0..35_100.0)
    }

    @Test
    fun liftingTheFingerRestartsTheMeasurementClock() {
        val session = PpgMeasurementSession()
        val flat = { tMs: Double -> PpgSample(timestampMs = tMs.toLong(), value = 190.0, spatialStdDev = 5.0) }
        assertEquals(null, runUntilTerminal(session, 0.0, 25_000.0, flat))
        // Lifted long enough to end the dropout grace, then covered again.
        assertEquals(null, runUntilTerminal(session, 25_000.0, 27_000.0, ::uncoveredSample))
        // Without the reset the 35 s measurement clock would expire at 35 s; it must now run until 62 s, but the
        // absolute session cap ends it at 60 s.
        val (outcome, atMs) = runUntilTerminal(session, 27_000.0, 70_000.0, flat) ?: error("never ended")
        assertEquals(PpgFrameOutcome.TimedOut(PpgTimeoutReason.WEAK_SIGNAL), outcome)
        assertTrue("ended at $atMs ms", atMs >= PpgMeasurementSession.MAX_TOTAL_SECONDS * 1_000f)
    }

    @Test
    fun resetStartsAFreshSession() {
        val session = PpgMeasurementSession()
        assertEquals(null, runUntilTerminal(session, 0.0, 40_000.0, ::uncoveredSample))
        session.reset()
        when (val outcome = session.onSample(uncoveredSample(41_000.0))) {
            is PpgFrameOutcome.Progress -> assertEquals(PpgQuality.NO_FINGER, outcome.snapshot.quality)
            else -> fail("expected progress after reset, got $outcome")
        }
    }

    @Test
    fun diagnosticsSeeEveryFrameWithItsVerdict() {
        val seen = mutableListOf<Pair<Long, PpgQuality>>()
        val session = PpgMeasurementSession(diagnostics = { sample, snap -> seen += sample.timestampMs to snap.quality })

        session.onSample(uncoveredSample(0.0))
        session.onSample(fingerSample(frameMs))

        assertEquals(listOf(0L to PpgQuality.NO_FINGER, frameMs.toLong() to PpgQuality.COLLECTING), seen)
    }

    /** Good 75 BPM signal with one sharp twitch at [twitchMs]. */
    private fun twitchSample(tMs: Double, twitchMs: Double): PpgSample {
        val twitch = if (tMs in twitchMs..twitchMs + 350.0) 40.0 * sin(PI * (tMs - twitchMs) / 350.0) else 0.0
        return PpgSample(tMs.toLong(), 195.0 + 2.0 * sin(2.0 * PI * 1.25 * tMs / 1_000.0) + twitch, spatialStdDev = 6.0)
    }

    @Test
    fun oneTwitchOnlyCostsTheSecondsAroundIt() {
        for (twitchMs in listOf(3_000.0, 10_000.0, 16_000.0, 19_000.0)) {
            val (outcome, atMs) = runUntilTerminal(PpgMeasurementSession(), 0.0, 60_000.0) { twitchSample(it, twitchMs) }
                ?: error("never ended")
            val completed = outcome as? PpgFrameOutcome.Completed ?: error("twitch at $twitchMs: $outcome")
            assertTrue("bpm ${completed.bpm}", completed.bpm in 73..77)
            assertTrue("twitch at $twitchMs finished at $atMs", atMs <= 32_000.0)
        }
    }

    @Test
    fun enoughGoodSignalIsAcceptedWhenTimeRunsOut() {
        // 13 s of pulse, then a finger pressed so hard that the pulse is gone.
        val (outcome, atMs) = runUntilTerminal(PpgMeasurementSession(), 0.0, 60_000.0) { tMs ->
            if (tMs < 13_000.0) fingerSample(tMs) else PpgSample(tMs.toLong(), 195.0, spatialStdDev = 6.0)
        } ?: error("never ended")
        val completed = outcome as? PpgFrameOutcome.Completed ?: error("got $outcome")
        assertTrue("finished at $atMs", atMs in 34_900.0..35_100.0)
        assertTrue("bpm ${completed.bpm}", completed.bpm in 70..74)
    }

    @Test
    fun framesWithMovingExposureNeverCountAsSignal() {
        val session = PpgMeasurementSession()
        for (i in 0 until 90) {
            val outcome = session.onSample(fingerSample(i * frameMs).copy(adjustingExposure = true))
            val progress = outcome as PpgFrameOutcome.Progress
            assertEquals(PpgRejectReason.ADJUSTING_EXPOSURE, progress.snapshot.rejectReason)
            assertEquals(0f, progress.measuredSeconds)
        }
    }
}
