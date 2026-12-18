package vn.uit.healthos.feature.coach.breathing

import android.content.Context
import android.os.Build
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
 * - Callers MUST call [cancel] in `DisposableEffect.onDispose` and `LifecycleEventEffect(Lifecycle.Event.ON_STOP)`.
 */
class BreathingHaptics(context: Context) {

    private val vibrator: Vibrator? = resolveVibrator(context.applicationContext)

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
            val effect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && supportsPrimitives) {
                primitiveEffectFor(phase)
            } else {
                fallbackOneShotFor(v, phase)
            }
            v.vibrate(effect)
        }
    }

    fun playCompleted() {
        val v = vibrator ?: return
        runCatching {
            if (!v.hasVibrator()) return
            val effect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && supportsPrimitives) {
                VibrationEffect.startComposition()
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.45f, 0)
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.65f, 140)
                    .compose()
            } else {
                oneShot(v, durationMs = 70L, amplitude = 65)
            }
            v.vibrate(effect)
        }
    }

    fun cancel() {
        runCatching { vibrator?.cancel() }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun primitiveEffectFor(phase: BreathingPhase): VibrationEffect = when (phase) {
        BreathingPhase.INHALE -> VibrationEffect.startComposition()
            .addPrimitive(VibrationEffect.Composition.PRIMITIVE_SLOW_RISE, 0.55f)
            .compose()
        BreathingPhase.HOLD -> VibrationEffect.startComposition()
            .addPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.45f)
            .compose()
        BreathingPhase.EXHALE -> VibrationEffect.startComposition()
            .addPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.55f, 0)
            .addPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.35f, 180)
            .addPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.18f, 220)
            .compose()
        BreathingPhase.REST -> VibrationEffect.startComposition()
            .addPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.25f)
            .compose()
    }

    private fun fallbackOneShotFor(vibrator: Vibrator, phase: BreathingPhase): VibrationEffect = when (phase) {
        BreathingPhase.INHALE -> oneShot(vibrator, durationMs = 85L, amplitude = 65)
        BreathingPhase.HOLD -> oneShot(vibrator, durationMs = 35L, amplitude = 45)
        BreathingPhase.EXHALE -> oneShot(vibrator, durationMs = 60L, amplitude = 40)
        BreathingPhase.REST -> oneShot(vibrator, durationMs = 30L, amplitude = 30)
    }

    private fun oneShot(vibrator: Vibrator, durationMs: Long, amplitude: Int): VibrationEffect {
        val safeAmplitude = if (vibrator.hasAmplitudeControl()) amplitude else VibrationEffect.DEFAULT_AMPLITUDE
        return VibrationEffect.createOneShot(durationMs, safeAmplitude)
    }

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
