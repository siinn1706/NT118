package vn.uit.healthos.feature.coach.breathing

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.annotation.RequiresApi

/**
 * Tactile pacing cues for [BreathingSheet] tuned for Linear Resonant Actuators (LRA).
 *
 * - API 31+: checks `areAllPrimitivesSupported(PRIMITIVE_LOW_TICK, PRIMITIVE_SLOW_RISE)` and composes distinct,
 *   gentle cues so the user can follow Inhale / Hold / Exhale / Rest with their eyes closed.
 * - API 29–30 (or API 31+ devices without primitive support): falls back to low-amplitude `VibrationEffect.createOneShot`.
 * - API 33+: cues are tagged as media vibration. They pace a guided exercise rather than answer a touch, so the
 *   system "Touch feedback" switch (which also governs hardware-feedback usage) must not silence them.
 * - Callers MUST call [cancel] in `DisposableEffect.onDispose` and `LifecycleEventEffect(Lifecycle.Event.ON_STOP)`.
 *   [cancel] only stops the vibrator while one of these cues can still be playing, because `Vibrator.cancel()` stops
 *   every vibration of this app, including an SOS alert that may have started since.
 */
class BreathingHaptics(context: Context) {

    private val vibrator: Vibrator? = resolveVibrator(context.applicationContext)

    /** `SystemClock.elapsedRealtime()` at which the last cue started here has certainly finished. */
    @Volatile
    private var activeUntilElapsedMs: Long = 0L

    private val supportsPrimitives: Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        runCatching {
            vibrator?.hasVibrator() == true &&
                vibrator.areAllPrimitivesSupported(
                    VibrationEffect.Composition.PRIMITIVE_LOW_TICK,
                    VibrationEffect.Composition.PRIMITIVE_SLOW_RISE,
                )
        }.getOrDefault(false)
    } else {
        false
    }

    fun playPhaseTransition(phase: BreathingPhase) {
        val v = vibrator ?: return
        runCatching {
            if (!v.hasVibrator()) return
            val cue = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && supportsPrimitives) {
                primitiveCueFor(v, phase)
            } else {
                fallbackOneShotFor(v, phase)
            }
            play(v, cue)
        }
    }

    fun playCompleted() {
        val v = vibrator ?: return
        runCatching {
            if (!v.hasVibrator()) return
            val cue = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && supportsPrimitives) {
                composedCue(
                    v,
                    Primitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.45f, 0),
                    Primitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.65f, 140),
                )
            } else {
                oneShot(v, durationMs = 70L, amplitude = 65)
            }
            play(v, cue)
        }
    }

    fun cancel() {
        if (!BreathingHapticsTiming.mayStillBePlaying(SystemClock.elapsedRealtime(), activeUntilElapsedMs)) return
        activeUntilElapsedMs = 0L
        runCatching { vibrator?.cancel() }
    }

    private fun play(vibrator: Vibrator, cue: Cue) {
        activeUntilElapsedMs = BreathingHapticsTiming.activeUntil(SystemClock.elapsedRealtime(), cue.durationMs)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            vibrator.vibrate(cue.effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_MEDIA))
        } else {
            vibrator.vibrate(cue.effect)
        }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun primitiveCueFor(vibrator: Vibrator, phase: BreathingPhase): Cue = when (phase) {
        BreathingPhase.INHALE -> composedCue(vibrator, Primitive(VibrationEffect.Composition.PRIMITIVE_SLOW_RISE, 0.55f))
        BreathingPhase.HOLD -> composedCue(vibrator, Primitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.45f))
        BreathingPhase.EXHALE -> composedCue(
            vibrator,
            Primitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.55f, 0),
            Primitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.35f, 180),
            Primitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.18f, 220),
        )
        BreathingPhase.REST -> composedCue(vibrator, Primitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.25f))
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun composedCue(vibrator: Vibrator, vararg primitives: Primitive): Cue {
        val composition = VibrationEffect.startComposition()
        primitives.forEach { composition.addPrimitive(it.id, it.scale, it.delayMs) }
        val reported = primitiveDurationsMs(vibrator)
        val durationMs = BreathingHapticsTiming.compositionDurationMs(
            delaysMs = primitives.map { it.delayMs },
            primitiveDurationsMs = reported?.let { known -> primitives.map { known[it.id] ?: 0 } },
        )
        return Cue(composition.compose(), durationMs)
    }

    /** How long the device plays each primitive these cues use, or null when it cannot tell. */
    @RequiresApi(Build.VERSION_CODES.S)
    private fun primitiveDurationsMs(vibrator: Vibrator): Map<Int, Int>? = runCatching {
        val durations = vibrator.getPrimitiveDurations(
            VibrationEffect.Composition.PRIMITIVE_LOW_TICK,
            VibrationEffect.Composition.PRIMITIVE_SLOW_RISE,
        )
        mapOf(
            VibrationEffect.Composition.PRIMITIVE_LOW_TICK to durations[0],
            VibrationEffect.Composition.PRIMITIVE_SLOW_RISE to durations[1],
        )
    }.getOrNull()

    private fun fallbackOneShotFor(vibrator: Vibrator, phase: BreathingPhase): Cue = when (phase) {
        BreathingPhase.INHALE -> oneShot(vibrator, durationMs = 85L, amplitude = 65)
        BreathingPhase.HOLD -> oneShot(vibrator, durationMs = 35L, amplitude = 45)
        BreathingPhase.EXHALE -> oneShot(vibrator, durationMs = 60L, amplitude = 40)
        BreathingPhase.REST -> oneShot(vibrator, durationMs = 30L, amplitude = 30)
    }

    private fun oneShot(vibrator: Vibrator, durationMs: Long, amplitude: Int): Cue {
        val safeAmplitude = if (vibrator.hasAmplitudeControl()) amplitude else VibrationEffect.DEFAULT_AMPLITUDE
        return Cue(VibrationEffect.createOneShot(durationMs, safeAmplitude), durationMs)
    }

    private class Cue(val effect: VibrationEffect, val durationMs: Long)

    private class Primitive(val id: Int, val scale: Float, val delayMs: Int = 0)

    private companion object {
        fun resolveVibrator(context: Context): Vibrator? = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                context.getSystemService(VibratorManager::class.java)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Vibrator::class.java)
            }
        }.getOrNull()
    }
}

/** The timing rules behind [BreathingHaptics.cancel]; nothing here touches Android. */
internal object BreathingHapticsTiming {
    /** Covers the gap between asking for a vibration and the actuator actually starting it. */
    const val START_LATENCY_MS = 100L

    /** Assumed length of a primitive whose duration the device does not report. */
    const val UNKNOWN_PRIMITIVE_MS = 600L

    fun activeUntil(nowElapsedMs: Long, effectDurationMs: Long): Long =
        nowElapsedMs + effectDurationMs.coerceAtLeast(0L) + START_LATENCY_MS

    fun mayStillBePlaying(nowElapsedMs: Long, activeUntilElapsedMs: Long): Boolean = nowElapsedMs < activeUntilElapsedMs

    /**
     * Length of a composition: each primitive waits its delay after the previous one ends, then plays for its own
     * duration. Durations the device reports as zero or does not report at all count as [UNKNOWN_PRIMITIVE_MS].
     */
    fun compositionDurationMs(delaysMs: List<Int>, primitiveDurationsMs: List<Int>?): Long =
        delaysMs.indices.sumOf { i ->
            val reported = primitiveDurationsMs?.getOrNull(i)?.takeIf { it > 0 }?.toLong()
            delaysMs[i].coerceAtLeast(0).toLong() + (reported ?: UNKNOWN_PRIMITIVE_MS)
        }
}
