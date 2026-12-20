package vn.uit.healthos.feature.ppg

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject
import vn.uit.healthos.BuildConfig
import vn.uit.healthos.R
import vn.uit.healthos.core.ui.UiText

enum class PpgPhase { GUIDE, MEASURING, RESULT }

data class PpgUiState(
    val phase: PpgPhase = PpgPhase.GUIDE,
    val quality: PpgQuality = PpgQuality.NO_FINGER,
    val liveBpm: Int? = null,
    val finalBpm: Int? = null,
    val measuredAtMs: Long? = null,
    val confidence: Float = 0f,
    val progress: Float = 0f,
    val elapsedSeconds: Float = 0f,
    val waveform: List<Float> = emptyList(),
    val saved: Boolean = false,
    val saving: Boolean = false,
    val errorMessage: UiText? = null,
)

/** Outcome of feeding one camera frame into a [PpgMeasurementSession]. */
internal sealed interface PpgFrameOutcome {
    data class Progress(val snapshot: PpgAnalysisSnapshot) : PpgFrameOutcome
    data class Completed(val bpm: Int, val snapshot: PpgAnalysisSnapshot) : PpgFrameOutcome
    data class TimedOut(val reason: PpgTimeoutReason) : PpgFrameOutcome
}

internal enum class PpgTimeoutReason { NO_FINGER, WEAK_SIGNAL }

/**
 * Session clocks for one measurement attempt, driven by camera frame timestamps:
 * - while no finger is detected, a generous placement timeout ([PpgMeasurementSession.GUIDE_IDLE_TIMEOUT_SECONDS])
 *   runs, so finding the right lens on a multi-camera bar does not eat into the measurement time;
 * - the measurement clock starts at the first frame with a finger and is cleared whenever the processor reports
 *   [PpgQuality.NO_FINGER] again (only after its dropout grace has expired);
 * - an absolute cap ([PpgMeasurementSession.MAX_TOTAL_SECONDS]) keeps the torch from running indefinitely.
 *
 * The result is the BPM of the current window once the finger has covered the lens without interruption for
 * [PpgMeasurementSession.TARGET_SECONDS]; when a clock runs out, a current good reading is still accepted.
 *
 * Not thread-safe: callers must synchronize externally.
 */
internal class PpgMeasurementSession(
    private val processor: PpgSignalProcessor = PpgSignalProcessor(),
    /** Sees every frame with the processor's verdict; used for on-device diagnostics in debug builds. */
    private val diagnostics: (PpgSample, PpgAnalysisSnapshot) -> Unit = { _, _ -> },
) {
    private var sessionStartMs: Long? = null
    private var guideIdleStartMs: Long? = null
    private var measurementStartMs: Long? = null

    fun reset() {
        processor.reset()
        sessionStartMs = null
        guideIdleStartMs = null
        measurementStartMs = null
    }

    fun onSample(sample: PpgSample): PpgFrameOutcome {
        val nowMs = sample.timestampMs
        val sessionStart = sessionStartMs ?: nowMs.also { sessionStartMs = it }
        val snap = processor.addSample(sample)
        diagnostics(sample, snap)

        if (snap.quality == PpgQuality.NO_FINGER) {
            measurementStartMs = null
            if (guideIdleStartMs == null) guideIdleStartMs = nowMs
        } else {
            guideIdleStartMs = null
            if (measurementStartMs == null) measurementStartMs = nowMs
        }

        val idleExpired = guideIdleStartMs?.let { secondsBetween(it, nowMs) >= GUIDE_IDLE_TIMEOUT_SECONDS } == true
        val measurementExpired =
            measurementStartMs?.let { secondsBetween(it, nowMs) >= MAX_MEASUREMENT_SECONDS } == true
        val totalExpired = secondsBetween(sessionStart, nowMs) >= MAX_TOTAL_SECONDS
        val goodBpm = if (snap.quality == PpgQuality.GOOD) snap.bpm else null
        val reachedTarget = snap.elapsedSeconds >= TARGET_SECONDS

        return when {
            goodBpm != null && (reachedTarget || measurementExpired || totalExpired) ->
                PpgFrameOutcome.Completed(goodBpm, snap)
            idleExpired -> PpgFrameOutcome.TimedOut(PpgTimeoutReason.NO_FINGER)
            measurementExpired || totalExpired -> PpgFrameOutcome.TimedOut(PpgTimeoutReason.WEAK_SIGNAL)
            else -> PpgFrameOutcome.Progress(snap)
        }
    }

    private fun secondsBetween(startMs: Long, endMs: Long): Float =
        ((endMs - startMs) / 1_000.0).coerceAtLeast(0.0).toFloat()

    companion object {
        const val TARGET_SECONDS = 20f
        const val MAX_MEASUREMENT_SECONDS = 35f
        const val GUIDE_IDLE_TIMEOUT_SECONDS = 45f
        const val MAX_TOTAL_SECONDS = 60f
    }
}

@HiltViewModel
class PpgViewModel @Inject constructor(
    private val repository: PpgRepository,
) : ViewModel() {

    /** Guards [session]: frames arrive on the camera analyzer thread, commands on main. */
    private val lock = Any()
    private val session = PpgMeasurementSession(
        diagnostics = if (BuildConfig.DEBUG) PpgDiagnostics()::onFrame else { _, _ -> },
    )

    private val _state = MutableStateFlow(PpgUiState())
    val state: StateFlow<PpgUiState> = _state.asStateFlow()

    fun startMeasurement() {
        synchronized(lock) {
            session.reset()
            _state.value = PpgUiState(phase = PpgPhase.MEASURING, quality = PpgQuality.NO_FINGER)
        }
    }

    fun cancelMeasurement() {
        synchronized(lock) {
            session.reset()
            _state.value = PpgUiState(phase = PpgPhase.GUIDE)
        }
    }

    fun onCameraError(message: String) {
        synchronized(lock) {
            session.reset()
            _state.update { it.copy(phase = PpgPhase.GUIDE, errorMessage = UiText.Raw(message)) }
        }
    }

    /** Called for every camera frame; see [PpgMeasurementSession] for the completion and timeout rules. */
    fun onFrameSample(sample: PpgSample) {
        synchronized(lock) {
            if (_state.value.phase != PpgPhase.MEASURING) return
            when (val outcome = session.onSample(sample)) {
                is PpgFrameOutcome.Completed -> {
                    val snap = outcome.snapshot
                    val measuredAtMs = System.currentTimeMillis()
                    session.reset()
                    _state.update {
                        it.copy(
                            phase = PpgPhase.RESULT,
                            quality = PpgQuality.GOOD,
                            finalBpm = outcome.bpm,
                            measuredAtMs = measuredAtMs,
                            liveBpm = outcome.bpm,
                            confidence = snap.confidence,
                            progress = 1f,
                            elapsedSeconds = snap.elapsedSeconds,
                            waveform = snap.waveform,
                            saved = false,
                        )
                    }
                }
                is PpgFrameOutcome.TimedOut -> {
                    session.reset()
                    val message = when (outcome.reason) {
                        PpgTimeoutReason.NO_FINGER -> R.string.ppg_no_finger_timeout
                        PpgTimeoutReason.WEAK_SIGNAL -> R.string.ppg_signal_timeout
                    }
                    _state.update {
                        it.copy(
                            phase = PpgPhase.GUIDE,
                            quality = PpgQuality.LOW_QUALITY,
                            liveBpm = null,
                            errorMessage = UiText.Res(message),
                        )
                    }
                }
                is PpgFrameOutcome.Progress -> {
                    val snap = outcome.snapshot
                    _state.update {
                        it.copy(
                            quality = snap.quality,
                            liveBpm = if (snap.quality == PpgQuality.GOOD) snap.bpm else null,
                            confidence = snap.confidence,
                            progress = (snap.elapsedSeconds / TARGET_SECONDS).coerceIn(0f, 1f),
                            // Past the target the session waits for a good reading; never show "21 / 20 s".
                            elapsedSeconds = snap.elapsedSeconds.coerceAtMost(TARGET_SECONDS),
                            waveform = snap.waveform,
                        )
                    }
                }
            }
        }
    }

    fun saveResult() {
        val current = _state.value
        val bpm = current.finalBpm ?: return
        if (current.saving || current.saved) return
        val measuredAtMs = current.measuredAtMs ?: System.currentTimeMillis()
        viewModelScope.launch {
            _state.update { it.copy(saving = true) }
            repository.saveHeartRate(bpm, measuredAtMs)
            _state.update { it.copy(saving = false, saved = true) }
        }
    }

    companion object {
        const val TARGET_SECONDS = PpgMeasurementSession.TARGET_SECONDS
    }
}
