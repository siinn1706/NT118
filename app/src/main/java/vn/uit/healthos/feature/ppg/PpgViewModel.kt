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
import kotlin.math.abs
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
    /** [measuredSeconds] is the usable signal so far, including a window that is still filling. */
    data class Progress(val snapshot: PpgAnalysisSnapshot, val measuredSeconds: Float) : PpgFrameOutcome

    /** [snapshot] is the last good one. */
    data class Completed(val bpm: Int, val snapshot: PpgAnalysisSnapshot, val measuredSeconds: Float) : PpgFrameOutcome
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
 * Good stretches add up: every window the processor accepts contributes the time it covers, so a twitch only costs
 * the seconds around it. The result is the median BPM once [PpgMeasurementSession.TARGET_SECONDS] of good signal are
 * collected; when a clock runs out, [PpgMeasurementSession.MIN_RESULT_SECONDS] are enough. Lifting the finger starts
 * over.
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
    private var goodMs = 0L
    private var goodUntilMs = Long.MIN_VALUE
    private var lastGood: PpgAnalysisSnapshot? = null
    private val readings = mutableListOf<Int>()

    fun reset() {
        processor.reset()
        sessionStartMs = null
        guideIdleStartMs = null
        measurementStartMs = null
        clearReadings()
    }

    private fun clearReadings() {
        goodMs = 0L
        goodUntilMs = Long.MIN_VALUE
        lastGood = null
        readings.clear()
    }

    fun onSample(sample: PpgSample): PpgFrameOutcome {
        val nowMs = sample.timestampMs
        val sessionStart = sessionStartMs ?: nowMs.also { sessionStartMs = it }
        val snap = processor.addSample(sample)
        diagnostics(sample, snap)

        if (snap.quality == PpgQuality.NO_FINGER) {
            measurementStartMs = null
            clearReadings()
            if (guideIdleStartMs == null) guideIdleStartMs = nowMs
        } else {
            guideIdleStartMs = null
            if (measurementStartMs == null) measurementStartMs = nowMs
        }
        if (snap.quality == PpgQuality.GOOD && snap.bpm != null) collect(snap, snap.bpm, nowMs)

        val idleExpired = guideIdleStartMs?.let { secondsBetween(it, nowMs) >= GUIDE_IDLE_TIMEOUT_SECONDS } == true
        val measurementExpired =
            measurementStartMs?.let { secondsBetween(it, nowMs) >= MAX_MEASUREMENT_SECONDS } == true
        val totalExpired = secondsBetween(sessionStart, nowMs) >= MAX_TOTAL_SECONDS
        val expired = measurementExpired || totalExpired
        val goodSeconds = goodMs / 1_000f
        val good = lastGood
        val bpm = if (goodSeconds >= (if (expired) MIN_RESULT_SECONDS else TARGET_SECONDS)) agreedBpm() else null

        return when {
            bpm != null && good != null -> PpgFrameOutcome.Completed(bpm, good, goodSeconds)
            idleExpired -> PpgFrameOutcome.TimedOut(PpgTimeoutReason.NO_FINGER)
            expired -> PpgFrameOutcome.TimedOut(PpgTimeoutReason.WEAK_SIGNAL)
            else -> {
                val filling = if (snap.quality == PpgQuality.COLLECTING) snap.elapsedSeconds else 0f
                PpgFrameOutcome.Progress(snap, goodSeconds + filling)
            }
        }
    }

    /** Adds the part of this good window that earlier good windows did not already cover. */
    private fun collect(snap: PpgAnalysisSnapshot, bpm: Int, nowMs: Long) {
        val windowStartMs = nowMs - (snap.windowSeconds * 1_000f).toLong()
        goodMs += (nowMs - maxOf(windowStartMs, goodUntilMs)).coerceAtLeast(0L)
        goodUntilMs = nowMs
        lastGood = snap
        readings += bpm
    }

    /** Median reading, or null while the readings contradict each other. */
    private fun agreedBpm(): Int? {
        if (readings.isEmpty()) return null
        val median = readings.sorted()[readings.size / 2]
        val tolerance = maxOf(MIN_AGREEMENT_BPM, median * AGREEMENT_SHARE_OF_BPM)
        val agreeing = readings.count { abs(it - median) <= tolerance }
        return median.takeIf { agreeing >= readings.size * MIN_AGREEING_READINGS }
    }

    private fun secondsBetween(startMs: Long, endMs: Long): Float =
        ((endMs - startMs) / 1_000.0).coerceAtLeast(0.0).toFloat()

    companion object {
        const val TARGET_SECONDS = 20f
        /** Enough good signal to report a result when time runs out: one full analysis window. */
        const val MIN_RESULT_SECONDS = 10f
        const val MAX_MEASUREMENT_SECONDS = 35f
        const val GUIDE_IDLE_TIMEOUT_SECONDS = 45f
        const val MAX_TOTAL_SECONDS = 60f
        private const val MIN_AGREEMENT_BPM = 5.0
        private const val AGREEMENT_SHARE_OF_BPM = 0.10
        private const val MIN_AGREEING_READINGS = 0.7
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
                            elapsedSeconds = outcome.measuredSeconds,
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
                            progress = (outcome.measuredSeconds / TARGET_SECONDS).coerceIn(0f, 1f),
                            elapsedSeconds = outcome.measuredSeconds.coerceAtMost(TARGET_SECONDS),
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
