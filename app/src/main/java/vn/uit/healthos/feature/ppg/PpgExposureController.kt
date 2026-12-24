package vn.uit.healthos.feature.ppg

import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt

/** Exposure the camera should apply; [Locked] and [Manual] also hold white balance still. */
internal sealed interface PpgExposure {
    /** Auto-exposure runs freely while the user looks for the lens. */
    data object Auto : PpgExposure

    /** Auto-exposure locked, shifted by [compensationIndex] steps (which still applies while the lock is held). */
    data class Locked(val compensationIndex: Int) : PpgExposure

    /** Auto-exposure off, with explicit sensor values. */
    data class Manual(val exposureTimeNs: Long, val sensitivity: Int) : PpgExposure
}

/** What the bound camera lets an app change about exposure. */
internal data class PpgExposureCapabilities(
    val compensationIndexRange: IntRange = 0..0,
    /** Stops (EV) per compensation index. */
    val compensationStep: Double = 0.0,
    /** Null when the camera has no manual sensor control. */
    val exposureTimeRangeNs: LongRange? = null,
    val sensitivityRange: IntRange? = null,
) {
    val supportsCompensation: Boolean get() = compensationStep > 0.0 && !compensationIndexRange.isEmpty()
    val supportsManual: Boolean get() = exposureTimeRangeNs != null && sensitivityRange != null
}

/**
 * Brings the red channel of a covered lens into the sensor's usable range before a measurement starts.
 *
 * Auto-exposure meters luminance, and a pure red picture cannot exceed Y ≈ 76, so on a torch-lit fingertip it keeps
 * brightening until red clips at 255 and the pulse is gone. Once the finger has covered the lens for
 * [PLACEMENT_MS], this locks auto-exposure and steps exposure compensation until red is inside [ACCEPTED_RED]; when
 * compensation runs out it switches to manual sensor values. If neither gets there it stops after [MAX_STEPS] and
 * lets the measurement run with what it has.
 *
 * [onSample] marks frames taken while exposure is still moving, so brightness steps never enter the pulse window.
 *
 * Not thread-safe: call it from the analyzer thread only.
 */
internal class PpgExposureController(
    private val capabilities: PpgExposureCapabilities,
    private val onExposureChange: (PpgExposure) -> Unit,
) {
    private enum class Phase { SEARCHING, ADJUSTING, SETTLED }

    private var phase = Phase.SEARCHING
    private var exposure: PpgExposure = PpgExposure.Auto
    private var manualStops = 0.0
    private var steps = 0
    private var reachedTarget = false

    private var coveredSinceMs: Long? = null
    private var uncoveredSinceMs: Long? = null
    private var outOfRangeSinceMs: Long? = null
    private var appliedAtMs = 0L
    private var redSum = 0.0
    private var redCount = 0

    fun onSample(sample: PpgSample): PpgSample {
        val y = sample.meanY ?: return sample
        val v = sample.meanV ?: return sample
        val red = PpgChannels.red(y, v)
        val nowMs = sample.timestampMs
        val covered = isFingerCovering(sample)
        if (covered) {
            uncoveredSinceMs = null
            if (coveredSinceMs == null) coveredSinceMs = nowMs
        } else {
            coveredSinceMs = null
            if (uncoveredSinceMs == null) uncoveredSinceMs = nowMs
        }

        when (phase) {
            Phase.SEARCHING -> if (covered && elapsed(coveredSinceMs, nowMs) >= PLACEMENT_MS) {
                phase = Phase.ADJUSTING
                steps = 0
                manualStops = 0.0
                correct(red, nowMs)
            }
            // A step can briefly make the finger too dark for the color gate, so only a long loss counts as lifted.
            Phase.ADJUSTING -> if (elapsed(uncoveredSinceMs, nowMs) >= ADJUSTING_LIFT_MS) {
                release()
            } else {
                measureStep(red, nowMs)
            }
            Phase.SETTLED -> if (elapsed(uncoveredSinceMs, nowMs) > SETTLED_LIFT_MS) {
                release()
            } else {
                watchDrift(red, covered, nowMs)
            }
        }
        val adjusting = phase == Phase.ADJUSTING || (phase == Phase.SEARCHING && covered)
        return if (adjusting) sample.copy(adjustingExposure = true) else sample
    }

    private fun measureStep(red: Double, nowMs: Long) {
        if (nowMs - appliedAtMs < STEP_SETTLE_MS) return
        redSum += red
        redCount++
        if (nowMs - appliedAtMs < STEP_SETTLE_MS + STEP_MEASURE_MS) return
        val meanRed = redSum / redCount
        when {
            meanRed in ACCEPTED_RED -> settle(reached = true)
            steps >= MAX_STEPS -> settle(reached = false)
            else -> correct(meanRed, nowMs)
        }
    }

    /** Pressure changes can push red out of range later; a camera that never got there is not asked again. */
    private fun watchDrift(red: Double, covered: Boolean, nowMs: Long) {
        if (!reachedTarget || !covered || red in USABLE_RED) {
            outOfRangeSinceMs = null
            return
        }
        if (outOfRangeSinceMs == null) outOfRangeSinceMs = nowMs
        if (elapsed(outOfRangeSinceMs, nowMs) >= DRIFT_MS) {
            phase = Phase.ADJUSTING
            steps = 0
            correct(red, nowMs)
        }
    }

    private fun correct(red: Double, nowMs: Long) {
        val next = nextExposure(red)
        if (next == null) {
            settle(reached = false)
            return
        }
        steps++
        apply(next)
        appliedAtMs = nowMs
        redSum = 0.0
        redCount = 0
    }

    /** The next exposure to try, or null when the camera has nothing left to offer in the needed direction. */
    private fun nextExposure(red: Double): PpgExposure? {
        val delta = stopsTowardTarget(red)
        if (exposure !is PpgExposure.Manual) {
            val current = (exposure as? PpgExposure.Locked)?.compensationIndex
            val wanted = if (capabilities.supportsCompensation) {
                ((current ?: 0) + (delta / capabilities.compensationStep).roundToInt())
                    .coerceIn(capabilities.compensationIndexRange)
            } else {
                0
            }
            // The first step always locks, even when red is already fine.
            if (current == null || wanted != current) return PpgExposure.Locked(wanted)
            if (!capabilities.supportsManual) return null
            manualStops = 0.0
            return manualExposure(manualStops, capabilities)
        }
        manualStops += delta
        return manualExposure(manualStops, capabilities).takeIf { it != exposure }
    }

    private fun settle(reached: Boolean) {
        // A camera without any exposure control still gets the plain lock.
        if (exposure == PpgExposure.Auto) apply(PpgExposure.Locked(0))
        reachedTarget = reached
        outOfRangeSinceMs = null
        phase = Phase.SETTLED
    }

    private fun release() {
        phase = Phase.SEARCHING
        reachedTarget = false
        outOfRangeSinceMs = null
        apply(PpgExposure.Auto)
    }

    private fun apply(next: PpgExposure) {
        if (next == exposure) return
        exposure = next
        onExposureChange(next)
    }

    private fun elapsed(sinceMs: Long?, nowMs: Long): Long = if (sinceMs == null) -1L else nowMs - sinceMs

    companion object {
        const val PLACEMENT_MS = 500L
        const val TARGET_RED = 170.0

        /** The upper end leaves headroom for the brighter parts of an unevenly lit fingertip. */
        val ACCEPTED_RED = 80.0..200.0
        const val MAX_STEPS = 8

        /** Covers the request pipeline plus the few frames compensation needs to take effect. */
        const val STEP_SETTLE_MS = 400L
        private const val STEP_MEASURE_MS = 150L
        private const val ADJUSTING_LIFT_MS = 1_000L
        private const val SETTLED_LIFT_MS = 350L
        private const val DRIFT_MS = 1_000L
        private val USABLE_RED = 60.0..235.0
        private const val CLIPPED_RED = 240.0
        private const val MAX_STEP_STOPS = 2.0
        private const val DISPLAY_GAMMA = 2.2

        private const val BASE_EXPOSURE_NS = 8_333_333.0
        private const val BASE_SENSITIVITY = 100.0
        private const val MAX_EXPOSURE_NS = 16_666_667L

        /** Exposure change that would move [red] to [TARGET_RED]; a clipped value only says "much darker". */
        fun stopsTowardTarget(red: Double): Double {
            if (red >= CLIPPED_RED) return -MAX_STEP_STOPS
            val stops = DISPLAY_GAMMA * log2(TARGET_RED / red.coerceAtLeast(1.0))
            return stops.coerceIn(-MAX_STEP_STOPS, MAX_STEP_STOPS)
        }

        /**
         * [stops] relative to 1/120 s at ISO 100, preferring a longer exposure over gain (less noise) but staying
         * well inside a 30 fps frame.
         */
        fun manualExposure(stops: Double, capabilities: PpgExposureCapabilities): PpgExposure.Manual? {
            val times = capabilities.exposureTimeRangeNs ?: return null
            val sensitivities = capabilities.sensitivityRange ?: return null
            val total = BASE_EXPOSURE_NS * BASE_SENSITIVITY * 2.0.pow(stops)
            val longest = minOf(times.last, MAX_EXPOSURE_NS).coerceAtLeast(times.first)
            val timeNs = (total / sensitivities.first).toLong().coerceIn(times.first, longest)
            return PpgExposure.Manual(timeNs, (total / timeNs).roundToInt().coerceIn(sensitivities))
        }
    }
}
