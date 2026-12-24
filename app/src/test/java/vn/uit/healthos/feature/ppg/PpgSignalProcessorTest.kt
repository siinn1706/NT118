package vn.uit.healthos.feature.ppg

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

class PpgSignalProcessorTest {

    @Test
    fun synthetic72BpmSineWithNoiseAndDriftProducesAccurateBpm() {
        val processor = PpgSignalProcessor()
        val rng = Random(42)
        val freqHz = 1.2 // 72 BPM
        var last: PpgAnalysisSnapshot? = null

        // 15 seconds at ~30 fps with slight frame jitter, baseline drift, and white noise
        for (i in 0 until 450) {
            val tSec = i / 30.0
            val jitterMs = (rng.nextDouble(-2.0, 2.0)).toLong()
            val tsMs = (tSec * 1_000.0).toLong() + jitterMs
            val baselineDrift = 195.0 + 3.0 * sin(2.0 * PI * 0.08 * tSec)
            val pulse = 4.5 * sin(2.0 * PI * freqHz * tSec)
            val noise = rng.nextDouble(-0.4, 0.4)
            last = processor.addSample(PpgSample(timestampMs = tsMs, value = baselineDrift + pulse + noise, spatialStdDev = 6.0))
        }

        assertNotNull(last)
        assertEquals(PpgQuality.GOOD, last?.quality)
        val bpm = last?.bpm
        assertNotNull(bpm)
        assertTrue("Expected 72 ± 2 BPM, got $bpm", bpm!! in 70..74)
    }

    @Test
    fun flatSignalIsRejectedAsLowQuality() {
        val processor = PpgSignalProcessor()
        var last: PpgAnalysisSnapshot? = null
        for (i in 0 until 360) {
            val tsMs = (i * 1000L) / 30L
            last = processor.addSample(PpgSample(timestampMs = tsMs, value = 190.0, spatialStdDev = 5.0))
        }
        assertEquals(PpgQuality.LOW_QUALITY, last?.quality)
        assertNull(last?.bpm)
    }

    @Test
    fun signalWithMotionSpikesIsRejected() {
        val processor = PpgSignalProcessor()
        var last: PpgAnalysisSnapshot? = null
        for (i in 0 until 400) {
            val tSec = i / 30.0
            val tsMs = (tSec * 1_000.0).toLong()
            val spike = if (i == 220 || i == 221) 45.0 else 0.0
            val value = 195.0 + 1.5 * sin(2.0 * PI * 1.2 * tSec) + spike
            last = processor.addSample(PpgSample(timestampMs = tsMs, value = value, spatialStdDev = 7.0))
        }
        assertEquals(PpgQuality.LOW_QUALITY, last?.quality)
        assertNull(last?.bpm)
    }

    @Test
    fun uncoveredLensReturnsNoFinger() {
        val processor = PpgSignalProcessor()
        val snap = processor.addSample(PpgSample(timestampMs = 1_000L, value = 110.0, spatialStdDev = 45.0))
        assertEquals(PpgQuality.NO_FINGER, snap.quality)
        assertNull(snap.bpm)
    }

    private fun fingerSample(tSec: Double, freqHz: Double) = PpgSample(
        timestampMs = (tSec * 1_000.0).toLong(),
        value = 195.0 + 4.5 * sin(2.0 * PI * freqHz * tSec),
        spatialStdDev = 6.0,
    )

    @Test
    fun liftingTheFingerDropsTheWindowAndRestartsTheSegment() {
        val processor = PpgSignalProcessor()
        var tSec = 0.0
        repeat(300) { // 10 s at 72 BPM
            processor.addSample(fingerSample(tSec, freqHz = 1.2))
            tSec += 1 / 30.0
        }
        repeat(60) { frame -> // 2 s with the lens uncovered
            val snap = processor.addSample(
                PpgSample(timestampMs = (tSec * 1_000.0).toLong(), value = 110.0, spatialStdDev = 45.0),
            )
            if (frame < 9) {
                // The first frames of a dropout are bridged with the last snapshot of the running segment.
                assertTrue("frame $frame should be bridged", snap.quality != PpgQuality.NO_FINGER)
                assertTrue(snap.elapsedSeconds > 9.5f)
            } else {
                assertEquals(PpgQuality.NO_FINGER, snap.quality)
                assertEquals(0f, snap.elapsedSeconds)
            }
            tSec += 1 / 30.0
        }

        val firstBack = processor.addSample(fingerSample(tSec, freqHz = 1.5))
        assertEquals(PpgQuality.COLLECTING, firstBack.quality)
        assertEquals(0f, firstBack.elapsedSeconds)
        tSec += 1 / 30.0

        var last: PpgAnalysisSnapshot = firstBack
        repeat(420) { // 14 s at 90 BPM
            last = processor.addSample(fingerSample(tSec, freqHz = 1.5))
            tSec += 1 / 30.0
        }

        assertEquals(PpgQuality.GOOD, last.quality)
        val bpm = last.bpm
        assertNotNull(bpm)
        assertTrue("Expected 90 ± 2 BPM from the new segment only, got $bpm", bpm!! in 88..92)
        assertTrue(last.elapsedSeconds in 13.5f..14.5f)
    }

    @Test
    fun frameGapRestartsTheSegment() {
        val processor = PpgSignalProcessor()
        var tSec = 0.0
        repeat(240) {
            processor.addSample(fingerSample(tSec, freqHz = 1.2))
            tSec += 1 / 30.0
        }

        val afterGap = processor.addSample(fingerSample(tSec + 1.0, freqHz = 1.2))

        assertEquals(PpgQuality.COLLECTING, afterGap.quality)
        assertEquals(0f, afterGap.elapsedSeconds)
    }

    @Test
    fun segmentLengthKeepsGrowingPastTheAnalysisWindow() {
        val processor = PpgSignalProcessor()
        var last: PpgAnalysisSnapshot? = null
        for (i in 0 until 750) { // 25 s, window is 20 s
            last = processor.addSample(fingerSample(i / 30.0, freqHz = 1.2))
        }

        assertTrue("elapsed was ${last?.elapsedSeconds}", (last?.elapsedSeconds ?: 0f) >= 24.9f)
        assertEquals(PpgQuality.GOOD, last?.quality)
    }

    @Test
    fun yuvFingerCheckRejectsWarmTabletopDarkPocketGlareAndRoomScene() {
        val processor = PpgSignalProcessor()
        // Warm tabletop / sunlit room: Y=140, U=125 (>= 120), V=150 (< 155), low spatialStdDev.
        val tabletop = processor.addSample(
            PpgSample(
                timestampMs = 1_000L,
                value = PpgChannels.extractSignal(140.0, 125.0, 150.0),
                spatialStdDev = 8.0,
                meanY = 140.0,
                meanU = 125.0,
                meanV = 150.0,
            ),
        )
        assertEquals(PpgQuality.NO_FINGER, tabletop.quality)

        // Dark pocket: near-black and chroma-neutral.
        val dark = processor.addSample(yuvSample(1_033L, y = 15.0, u = 128.0, v = 128.0, vStdDev = 5.0))
        assertEquals(PpgQuality.NO_FINGER, dark.quality)

        // Overexposed white glare: very bright and chroma-neutral.
        val overexposed = processor.addSample(yuvSample(1_066L, y = 248.0, u = 128.0, v = 128.0, vStdDev = 5.0))
        assertEquals(PpgQuality.NO_FINGER, overexposed.quality)

        // Uncovered lens looking at a room: neutral chroma with a lot of spatial texture.
        val room = processor.addSample(yuvSample(1_100L, y = 130.0, u = 128.0, v = 128.0, vStdDev = 35.0))
        assertEquals(PpgQuality.NO_FINGER, room.quality)

        // Bright warm surface under the torch: red is high but not clipped and V stays below the finger range.
        val brightWarm = processor.addSample(yuvSample(1_133L, y = 200.0, u = 120.0, v = 150.0, vStdDev = 8.0))
        assertEquals(PpgQuality.NO_FINGER, brightWarm.quality)
    }

    private fun yuvSample(tsMs: Long, y: Double, u: Double, v: Double, vStdDev: Double = 6.0) = PpgSample(
        timestampMs = tsMs,
        value = PpgChannels.extractSignal(y, u, v),
        spatialStdDev = vStdDev,
        meanY = y,
        meanU = u,
        meanV = v,
    )

    @Test
    fun dimEdgeLitFingerOnAWideCameraBarIsAcceptedAndMeasured() {
        // Torch far from the main lens lights the fingertip only from its edge: Y is low, the color stays deep red.
        val processor = PpgSignalProcessor()
        val freqHz = 1.2 // 72 BPM
        var last: PpgAnalysisSnapshot? = null
        for (i in 0 until 450) {
            val tSec = i / 30.0
            val pulse = 3.0 * sin(2.0 * PI * freqHz * tSec)
            val y = 28.0 + 0.4 * pulse
            val v = 168.0 + 1.5 * pulse
            last = processor.addSample(yuvSample((tSec * 1_000.0).toLong(), y = y, u = 105.0, v = v))
            assertTrue("frame $i rejected as no finger", last.quality != PpgQuality.NO_FINGER)
        }
        assertEquals(PpgQuality.GOOD, last?.quality)
        val bpm = last?.bpm
        assertNotNull(bpm)
        assertTrue("Expected 72 ± 2 BPM from a dim edge-lit finger, got $bpm", bpm!! in 70..74)
    }

    @Test
    fun saturatedTorchFingerIsAcceptedAndMeasuredThroughGreen() {
        // A strong torch clips red at Y around 225, where V can no longer reach the normal-light threshold.
        val processor = PpgSignalProcessor()
        val freqHz = 1.25 // 75 BPM
        var last: PpgAnalysisSnapshot? = null
        for (i in 0 until 450) {
            val tSec = i / 30.0
            val pulse = 3.0 * sin(2.0 * PI * freqHz * tSec)
            val y = 225.0 + pulse
            // Hold the clipped red constant so only green carries the pulse.
            val v = 128.0 + (PpgChannels.red(225.0, 149.0) - y) / 1.402
            assertTrue(PpgChannels.isRedSaturated(y, v))
            last = processor.addSample(yuvSample((tSec * 1_000.0).toLong(), y = y, u = 108.0, v = v))
            assertTrue("frame $i rejected as no finger", last.quality != PpgQuality.NO_FINGER)
        }
        assertEquals(PpgQuality.GOOD, last?.quality)
        val bpm = last?.bpm
        assertNotNull(bpm)
        assertTrue("Expected 75 ± 2 BPM via the green channel, got $bpm", bpm!! in 73..77)
    }

    private fun uncoveredSample(tSec: Double) =
        PpgSample(timestampMs = (tSec * 1_000.0).toLong(), value = 110.0, spatialStdDev = 45.0)

    @Test
    fun shortDropoutMidMeasurementKeepsTheSegment() {
        val processor = PpgSignalProcessor()
        var tSec = 0.0
        repeat(360) { // 12 s
            processor.addSample(fingerSample(tSec, freqHz = 1.2))
            tSec += 1 / 30.0
        }
        val beforeDropout = processor.addSample(fingerSample(tSec, freqHz = 1.2))
        tSec += 1 / 30.0
        repeat(3) {
            val held = processor.addSample(uncoveredSample(tSec))
            assertEquals(beforeDropout, held)
            tSec += 1 / 30.0
        }
        var last: PpgAnalysisSnapshot = beforeDropout
        repeat(240) { // 8 s more
            last = processor.addSample(fingerSample(tSec, freqHz = 1.2))
            tSec += 1 / 30.0
        }
        assertEquals(PpgQuality.GOOD, last.quality)
        assertTrue("segment restarted: ${last.elapsedSeconds}", last.elapsedSeconds >= 20f)
        assertTrue(last.bpm!! in 70..74)
    }

    @Test
    fun shortDropoutAtFifteenFpsKeepsTheSegment() {
        val processor = PpgSignalProcessor()
        val step = 1 / 15.0
        var tSec = 0.0
        repeat(180) { // 12 s at 15 fps
            processor.addSample(fingerSample(tSec, freqHz = 1.2))
            tSec += step
        }
        repeat(5) { // ~333 ms without a finger
            assertTrue(processor.addSample(uncoveredSample(tSec)).quality != PpgQuality.NO_FINGER)
            tSec += step
        }
        val resumed = processor.addSample(fingerSample(tSec, freqHz = 1.2))
        assertTrue("segment restarted: ${resumed.elapsedSeconds}", resumed.elapsedSeconds > 12f)
    }

    @Test
    fun dropoutLongerThanTheGraceWindowResetsTheSegment() {
        val processor = PpgSignalProcessor()
        val step = 1 / 15.0
        var tSec = 0.0
        repeat(180) {
            processor.addSample(fingerSample(tSec, freqHz = 1.2))
            tSec += step
        }
        // Six frames at 15 fps span 333 ms; the seventh is past 350 ms even though fewer than 10 frames were lost.
        val qualities = List(7) {
            processor.addSample(uncoveredSample(tSec)).quality.also { tSec += step }
        }
        assertTrue(qualities.take(6).none { it == PpgQuality.NO_FINGER })
        assertEquals(PpgQuality.NO_FINGER, qualities.last())

        val resumed = processor.addSample(fingerSample(tSec, freqHz = 1.2))
        assertEquals(PpgQuality.COLLECTING, resumed.quality)
        assertEquals(0f, resumed.elapsedSeconds)
    }

    @Test
    fun noFingerBeforeAnySegmentIsReportedImmediately() {
        val processor = PpgSignalProcessor()
        repeat(5) { i ->
            assertEquals(PpgQuality.NO_FINGER, processor.addSample(uncoveredSample(i / 30.0)).quality)
        }
    }

    @Test
    fun yuvReconstructedRedChannelExtractsAccurateBpm() {
        val processor = PpgSignalProcessor()
        val freqHz = 1.25 // 75 BPM
        var last: PpgAnalysisSnapshot? = null
        // Construct realistic finger YUV where R = Y + 1.402*(V - 128) stays below 248 and carries pulse.
        for (i in 0 until 450) {
            val tSec = i / 30.0
            val tsMs = (tSec * 1_000.0).toLong()
            val pulse = 4.0 * sin(2.0 * PI * freqHz * tSec)
            val y = 95.0 + 0.6 * pulse
            val u = 95.0
            val v = 200.0 + 2.5 * pulse // R ~= 95 + 1.402*72 ~= 196 (< 248)
            last = processor.addSample(
                PpgSample(
                    timestampMs = tsMs,
                    value = PpgChannels.extractSignal(y, u, v),
                    spatialStdDev = 6.0,
                    meanY = y,
                    meanU = u,
                    meanV = v,
                ),
            )
        }
        assertEquals(PpgQuality.GOOD, last?.quality)
        val bpm = last?.bpm
        assertNotNull(bpm)
        assertTrue("Expected 75 ± 2 BPM from Y+U+V red channel, got $bpm", bpm!! in 73..77)
    }

    @Test
    fun saturatedRedChannelFallsBackToGreenWithoutLosingPulse() {
        val processor = PpgSignalProcessor()
        val freqHz = 1.15 // 69 BPM
        var last: PpgAnalysisSnapshot? = null
        // Bright torch clips Red > 248, while Green (~50) still oscillates cleanly with the pulse.
        for (i in 0 until 450) {
            val tSec = i / 30.0
            val tsMs = (tSec * 1_000.0).toLong()
            val pulse = 3.0 * sin(2.0 * PI * freqHz * tSec)
            // Keep R = Y + 1.402*(V-128) = 252 (> 248) constant (clipped), while G = Y - 0.344*(U-128) - 0.714*(V-128) pulses.
            val y = 115.0 + pulse
            val v = 128.0 + (252.0 - y) / 1.402
            val u = 90.0
            assertTrue(PpgChannels.isRedSaturated(y, v))
            last = processor.addSample(
                PpgSample(
                    timestampMs = tsMs,
                    value = PpgChannels.extractSignal(y, u, v),
                    spatialStdDev = 6.0,
                    meanY = y,
                    meanU = u,
                    meanV = v,
                ),
            )
        }
        assertEquals(PpgQuality.GOOD, last?.quality)
        val bpm = last?.bpm
        assertNotNull(bpm)
        assertTrue("Expected 69 ± 2 BPM via saturated-Red fallback, got $bpm", bpm!! in 67..71)
    }

    @Test
    fun everyRejectedFrameSaysWhichCheckStoppedIt() {
        val processor = PpgSignalProcessor()
        assertEquals(PpgRejectReason.NO_FINGER, processor.addSample(uncoveredSample(0.0)).rejectReason)
        assertEquals(PpgRejectReason.COLLECTING, processor.addSample(fingerSample(0.1, freqHz = 1.2)).rejectReason)

        // A covered lens with no pulse at all: the flat line the Pixel 8 run showed.
        val flat = PpgSignalProcessor()
        var last: PpgAnalysisSnapshot? = null
        for (i in 0 until 300) {
            last = flat.addSample(PpgSample(timestampMs = (i * 1_000L) / 30, value = 195.0, spatialStdDev = 6.0))
        }
        assertEquals(PpgQuality.LOW_QUALITY, last?.quality)
        assertEquals(PpgRejectReason.LOW_AMPLITUDE, last?.rejectReason)
        assertTrue(last?.signalRms != null)

        val good = PpgSignalProcessor()
        var goodSnap: PpgAnalysisSnapshot? = null
        for (i in 0 until 450) goodSnap = good.addSample(fingerSample(i / 30.0, freqHz = 1.2))
        assertEquals(PpgQuality.GOOD, goodSnap?.quality)
        assertEquals(null, goodSnap?.rejectReason)
    }

    /** Blood-volume wave with a dicrotic bump; [phase] runs 0..1 over one beat. */
    private fun pulseWave(phase: Double, dicrotic: Double): Double {
        fun bump(center: Double, width: Double) = (-1..1).sumOf { k ->
            val d = (phase - center + k) / width
            exp(-d * d / 2.0)
        }
        return bump(0.22, 0.085) + dicrotic * bump(0.52, 0.11)
    }

    @Test
    fun slowPulseWithAStrongDicroticWaveIsCountedOncePerBeat() {
        for (heartRate in listOf(45, 50, 55, 60, 70, 90, 120)) {
            for (dicrotic in listOf(0.2, 0.35, 0.5)) {
                val processor = PpgSignalProcessor()
                var last: PpgAnalysisSnapshot? = null
                for (i in 0 until 450) {
                    val tSec = i / 30.0
                    // More blood absorbs more light, so red falls with each beat.
                    val value = 195.0 - 2.0 * pulseWave((tSec * heartRate / 60.0) % 1.0, dicrotic)
                    last = processor.addSample(PpgSample((tSec * 1_000.0).toLong(), value, spatialStdDev = 6.0))
                }
                val label = "$heartRate BPM, dicrotic $dicrotic: ${last?.rejectReason}"
                assertEquals(label, PpgQuality.GOOD, last?.quality)
                assertTrue("$label got ${last?.bpm}", last!!.bpm!! in heartRate - 2..heartRate + 2)
            }
        }
    }

    @Test
    fun noiseWithoutAPulseNeverCompletesAMeasurement() {
        repeat(20) { seed ->
            val rng = Random(seed)
            val session = PpgMeasurementSession()
            for (i in 0 until 1_100) {
                val value = 195.0 + rng.nextDouble(-3.0, 3.0)
                val outcome = session.onSample(PpgSample((i * 1_000L) / 30, value, spatialStdDev = 6.0))
                assertTrue("seed $seed produced $outcome", outcome !is PpgFrameOutcome.Completed)
                if (outcome is PpgFrameOutcome.TimedOut) break
            }
        }
    }
}
