package vn.uit.healthos.feature.ppg

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.sin

/** Closed-loop checks against a simulated torch-lit fingertip whose red channel clips like a real sensor. */
class PpgExposureControllerTest {

    private val compensationOnly = PpgExposureCapabilities(compensationIndexRange = -24..24, compensationStep = 1 / 6.0)
    private val withManual = PpgExposureCapabilities(
        compensationIndexRange = -6..6,
        compensationStep = 1 / 3.0,
        exposureTimeRangeNs = 20_000L..1_000_000_000L,
        sensitivityRange = 50..3_200,
    )

    /**
     * [redAtAutoStops] is how many stops above clipping auto-exposure leaves red; exposure requests reach the frames
     * [latencyMs] later. Green is negligible, so once red clips no channel carries the pulse.
     */
    private class FakeCamera(
        private val capabilities: PpgExposureCapabilities,
        private val redAtAutoStops: Double,
        private val redAtManualBaseStops: Double = 0.0,
        private val honorsRequests: Boolean = true,
        private val latencyMs: Long = 150,
    ) {
        val requests = mutableListOf<PpgExposure>()
        private val pending = ArrayDeque<Pair<Long, PpgExposure>>()
        private var active: PpgExposure = PpgExposure.Auto
        private var nowMs = 0L
        var fingerOn = true
        var lightStops = 0.0
        val controller = PpgExposureController(capabilities) {
            requests += it
            pending.addLast(nowMs + latencyMs to it)
        }

        fun frame(tMs: Long, pulseHz: Double = 1.2): PpgSample {
            nowMs = tMs
            while (pending.isNotEmpty() && pending.first().first <= tMs) {
                val next = pending.removeFirst().second
                if (honorsRequests) active = next
            }
            if (!fingerOn) return controller.onSample(yuv(tMs, 120.0, 120.0, 120.0))
            val stops = lightStops + when (val e = active) {
                PpgExposure.Auto -> redAtAutoStops
                is PpgExposure.Locked -> redAtAutoStops + e.compensationIndex * capabilities.compensationStep
                is PpgExposure.Manual ->
                    redAtManualBaseStops + log2(e.exposureTimeNs * e.sensitivity / 833_333_300.0)
            }
            val pulse = 1.0 + 0.02 * sin(2.0 * PI * pulseHz * tMs / 1_000.0)
            val red = 255.0 * (2.0.pow(stops) * pulse).coerceAtMost(1.0).pow(1 / 2.2)
            return controller.onSample(yuv(tMs, red, 2.0, 0.0))
        }

        private fun yuv(tMs: Long, r: Double, g: Double, b: Double): PpgSample {
            val y = 0.299 * r + 0.587 * g + 0.114 * b
            val u = 128.0 - 0.168736 * r - 0.331264 * g + 0.5 * b
            val v = 128.0 + 0.5 * r - 0.418688 * g - 0.081312 * b
            return PpgSample(tMs, PpgChannels.extractSignal(y, u, v), spatialStdDev = 5.0, meanY = y, meanU = u, meanV = v)
        }
    }

    private fun PpgSample.red() = PpgChannels.red(meanY!!, meanV!!)

    private fun FakeCamera.runSession(untilMs: Long = 60_000): Pair<PpgFrameOutcome, Long>? {
        val session = PpgMeasurementSession()
        for (tMs in 0L..untilMs step 33) {
            val outcome = session.onSample(frame(tMs))
            if (outcome !is PpgFrameOutcome.Progress) return outcome to tMs
        }
        return null
    }

    @Test
    fun clippedRedIsUnmeasurableWhenTheCameraIgnoresExposureRequests() {
        val (outcome, _) = FakeCamera(compensationOnly, redAtAutoStops = 2.5, honorsRequests = false).runSession()!!
        assertEquals(PpgFrameOutcome.TimedOut(PpgTimeoutReason.WEAK_SIGNAL), outcome)
    }

    @Test
    fun compensationBringsClippedRedIntoRangeAndTheMeasurementCompletes() {
        val camera = FakeCamera(compensationOnly, redAtAutoStops = 2.5)
        val (outcome, atMs) = camera.runSession()!!
        assertTrue("got $outcome", outcome is PpgFrameOutcome.Completed)
        assertTrue((outcome as PpgFrameOutcome.Completed).bpm in 70..74)
        assertTrue("finished at $atMs ms", atMs < 25_000)
        assertTrue(camera.requests.all { it is PpgExposure.Locked })
    }

    @Test
    fun manualExposureTakesOverWhenCompensationRunsOut() {
        val camera = FakeCamera(withManual, redAtAutoStops = 5.0, redAtManualBaseStops = 1.5)
        val (outcome, _) = camera.runSession()!!
        assertTrue("got $outcome", outcome is PpgFrameOutcome.Completed)
        assertTrue(camera.requests.last() is PpgExposure.Manual)
    }

    @Test
    fun wellExposedFingerIsOnlyLocked() {
        val camera = FakeCamera(compensationOnly, redAtAutoStops = -1.29) // red ≈ 170
        for (tMs in 0L..5_000L step 33) camera.frame(tMs)
        assertEquals(listOf<PpgExposure>(PpgExposure.Locked(0)), camera.requests)
        assertFalse(camera.frame(5_016).adjustingExposure)
    }

    @Test
    fun cameraWithoutExposureControlStillGetsTheLockAndSettles() {
        val camera = FakeCamera(PpgExposureCapabilities(), redAtAutoStops = 2.0)
        var last = camera.frame(0)
        for (tMs in 33L..3_000L step 33) last = camera.frame(tMs)
        assertEquals(listOf<PpgExposure>(PpgExposure.Locked(0)), camera.requests)
        assertFalse(last.adjustingExposure)
    }

    @Test
    fun framesAreMarkedUntilRedIsInRange() {
        val camera = FakeCamera(compensationOnly, redAtAutoStops = 2.5)
        val frames = (0L..6_000L step 33).map { camera.frame(it) }
        assertTrue(frames.first().adjustingExposure)
        val settled = frames.dropWhile { it.adjustingExposure }
        assertTrue(settled.isNotEmpty())
        settled.forEach {
            assertFalse(it.adjustingExposure)
            assertTrue("red ${it.red()}", it.red() in 75.0..205.0) // the accepted mean plus the pulse itself
        }
    }

    @Test
    fun liftingTheFingerReturnsToAutoExposure() {
        val camera = FakeCamera(compensationOnly, redAtAutoStops = 2.5)
        for (tMs in 0L..5_000L step 33) camera.frame(tMs)
        camera.fingerOn = false
        for (tMs in 5_033L..6_000L step 33) assertFalse(camera.frame(tMs).adjustingExposure)
        assertEquals(PpgExposure.Auto, camera.requests.last())
    }

    @Test
    fun redDriftingIntoClippingIsCorrectedAgain() {
        val camera = FakeCamera(compensationOnly, redAtAutoStops = 1.0)
        for (tMs in 0L..5_000L step 33) camera.frame(tMs)
        val before = camera.requests.size
        camera.lightStops = 2.0
        var last = camera.frame(5_016)
        for (tMs in 5_049L..10_000L step 33) last = camera.frame(tMs)
        assertTrue(camera.requests.size > before)
        assertTrue("red ${last.red()}", last.red() in 75.0..205.0)
    }

    @Test
    fun manualValuesStayInsideTheSensorRangesAndA30FpsFrame() {
        for (stops in -12..12) {
            val manual = PpgExposureController.manualExposure(stops.toDouble(), withManual)!!
            assertTrue(manual.exposureTimeNs in 20_000L..16_666_667L)
            assertTrue(manual.sensitivity in 50..3_200)
        }
        assertEquals(null, PpgExposureController.manualExposure(0.0, compensationOnly))
    }
}
