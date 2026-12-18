package vn.uit.healthos.feature.coach.breathing

import kotlin.math.PI
import kotlin.math.cos

/**
 * Guided breathing cadence modes supported by the 1-minute VitalOrb breathing exercise.
 *
 * - [CALM_478]: 4 s inhale -> 7 s hold -> 8 s exhale (3 full cycles = 57 s), default for bedtime wind-down.
 * - [BOX_4444]: 4 s inhale -> 4 s hold -> 4 s exhale -> 4 s rest (capped cleanly at 60 s after the 4th exhale),
 *   default when slowing down an elevated PPG heart rate.
 */
enum class BreathingMode(
    val wire: String,
    val totalDurationMs: Long,
    internal val segments: List<BreathingSegment>,
) {
    CALM_478(
        wire = "calm_478",
        totalDurationMs = 57_000L,
        segments = listOf(
            BreathingSegment(BreathingPhase.INHALE, 4_000L),
            BreathingSegment(BreathingPhase.HOLD, 7_000L),
            BreathingSegment(BreathingPhase.EXHALE, 8_000L),
        ),
    ),
    BOX_4444(
        wire = "box_4444",
        totalDurationMs = 60_000L,
        segments = listOf(
            BreathingSegment(BreathingPhase.INHALE, 4_000L),
            BreathingSegment(BreathingPhase.HOLD, 4_000L),
            BreathingSegment(BreathingPhase.EXHALE, 4_000L),
            BreathingSegment(BreathingPhase.REST, 4_000L),
        ),
    ),
    ;

    val cycleDurationMs: Long = segments.sumOf { it.durationMs }

    companion object {
        fun fromWire(wire: String?): BreathingMode? = entries.firstOrNull { it.wire == wire }
    }
}

enum class BreathingPhase {
    INHALE,
    HOLD,
    EXHALE,
    REST,
}

internal data class BreathingSegment(
    val phase: BreathingPhase,
    val durationMs: Long,
)

/**
 * Snapshot of a breathing exercise at one point in time.
 *
 * [orbScale] is smoothly interpolated in `[0.72f..1.08f]` (or locked to `1.0f` when reduced motion is active).
 */
data class BreathingFrame(
    val phase: BreathingPhase,
    val phaseRemainingSec: Int,
    val totalRemainingSec: Int,
    val orbScale: Float,
    val completed: Boolean,
    val phaseProgress: Float = 0f,
    val totalProgress: Float = 0f,
    val cycleIndex: Int = 0,
)

/**
 * Pure-Kotlin breathing cadence state machine. Zero Android dependencies so every boundary, easing curve,
 * reduced-motion invariant and completion transition is verified directly on the JVM.
 */
object BreathingCycle {
    const val MIN_ORB_SCALE = 0.72f
    const val MAX_ORB_SCALE = 1.08f
    const val REDUCED_MOTION_ORB_SCALE = 1.0f

    fun frameAt(
        elapsedMs: Long,
        mode: BreathingMode,
        reducedMotion: Boolean = false,
    ): BreathingFrame {
        val totalMs = mode.totalDurationMs
        val clampedMs = elapsedMs.coerceAtLeast(0L)
        if (clampedMs >= totalMs) {
            return BreathingFrame(
                phase = BreathingPhase.EXHALE,
                phaseRemainingSec = 0,
                totalRemainingSec = 0,
                orbScale = if (reducedMotion) REDUCED_MOTION_ORB_SCALE else MIN_ORB_SCALE,
                completed = true,
                phaseProgress = 1f,
                totalProgress = 1f,
                cycleIndex = (totalMs / mode.cycleDurationMs).toInt(),
            )
        }

        val cycleMs = mode.cycleDurationMs
        val cycleIndex = (clampedMs / cycleMs).toInt()
        var offsetInCycle = clampedMs % cycleMs
        var currentSegment = mode.segments.last()
        for (segment in mode.segments) {
            if (offsetInCycle < segment.durationMs) {
                currentSegment = segment
                break
            }
            offsetInCycle -= segment.durationMs
        }

        val totalRemainingMs = totalMs - clampedMs
        val rawSegmentRemainingMs = currentSegment.durationMs - offsetInCycle
        val effectiveSegmentRemainingMs = minOf(rawSegmentRemainingMs, totalRemainingMs)
        val effectiveSegmentDurationMs = minOf(currentSegment.durationMs, offsetInCycle + totalRemainingMs).coerceAtLeast(1L)
        val phaseProgress = (offsetInCycle.toFloat() / effectiveSegmentDurationMs.toFloat()).coerceIn(0f, 1f)
        val totalProgress = (clampedMs.toFloat() / totalMs.toFloat()).coerceIn(0f, 1f)

        val orbScale = if (reducedMotion) {
            REDUCED_MOTION_ORB_SCALE
        } else {
            scaleFor(currentSegment.phase, phaseProgress)
        }

        return BreathingFrame(
            phase = currentSegment.phase,
            phaseRemainingSec = ceilSeconds(effectiveSegmentRemainingMs),
            totalRemainingSec = ceilSeconds(totalRemainingMs),
            orbScale = orbScale,
            completed = false,
            phaseProgress = phaseProgress,
            totalProgress = totalProgress,
            cycleIndex = cycleIndex,
        )
    }

    private fun scaleFor(phase: BreathingPhase, progress: Float): Float {
        val eased = easeInOutSine(progress)
        return when (phase) {
            BreathingPhase.INHALE -> MIN_ORB_SCALE + (MAX_ORB_SCALE - MIN_ORB_SCALE) * eased
            BreathingPhase.HOLD -> MAX_ORB_SCALE
            BreathingPhase.EXHALE -> MAX_ORB_SCALE - (MAX_ORB_SCALE - MIN_ORB_SCALE) * eased
            BreathingPhase.REST -> MIN_ORB_SCALE
        }.coerceIn(MIN_ORB_SCALE, MAX_ORB_SCALE)
    }

    private fun easeInOutSine(t: Float): Float {
        val clamped = t.coerceIn(0f, 1f).toDouble()
        return ((1.0 - cos(PI * clamped)) * 0.5).toFloat()
    }

    private fun ceilSeconds(remainingMs: Long): Int {
        if (remainingMs <= 0L) return 0
        return ((remainingMs + 999L) / 1_000L).toInt()
    }
}
