package vn.uit.healthos.feature.ppg

import android.util.Log
import java.util.Locale

/**
 * Debug-build logcat trace of a PPG session, so a failed measurement on a real phone can be diagnosed and replayed
 * offline: every frame as a CSV line under [FRAME_TAG] (the exact inputs [PpgSignalProcessor] consumes), and once a
 * second a summary under [TAG] with the reconstructed red channel, red dominance and why no BPM was produced.
 *
 * Capture with `adb logcat -s PpgFrame:V PpgDiag:D`.
 */
internal class PpgDiagnostics {
    private var lastSummaryAtMs: Long? = null
    private var framesSinceSummary = 0
    private val rejectCounts = mutableMapOf<PpgRejectReason, Int>()

    fun onFrame(sample: PpgSample, snapshot: PpgAnalysisSnapshot) {
        Log.v(
            FRAME_TAG,
            String.format(
                Locale.ROOT,
                "%d,%.2f,%.2f,%.2f,%.2f,%.3f,%s",
                sample.timestampMs,
                sample.meanY ?: Double.NaN,
                sample.meanU ?: Double.NaN,
                sample.meanV ?: Double.NaN,
                sample.spatialStdDev,
                sample.value,
                snapshot.quality,
            ),
        )
        framesSinceSummary++
        snapshot.rejectReason?.let { rejectCounts[it] = (rejectCounts[it] ?: 0) + 1 }

        val last = lastSummaryAtMs
        if (last == null) {
            lastSummaryAtMs = sample.timestampMs
            Log.d(TAG, "frame columns: timestampMs,meanY,meanU,meanV,vStdDev,signal,quality")
            return
        }
        if (sample.timestampMs - last < SUMMARY_INTERVAL_MS) return

        val y = sample.meanY
        val u = sample.meanU
        val v = sample.meanV
        val color = if (y != null && u != null && v != null) {
            val red = PpgChannels.red(y, v)
            String.format(
                Locale.ROOT,
                "Y=%.1f U=%.1f V=%.1f R=%.1f redDom=%.1f redSaturated=%b",
                y, u, v, red, red - PpgChannels.green(y, u, v), PpgChannels.isRedSaturated(y, v),
            )
        } else {
            String.format(Locale.ROOT, "value=%.2f", sample.value)
        }
        Log.d(
            TAG,
            String.format(
                Locale.ROOT,
                "%s vStd=%.1f quality=%s reason=%s rms=%s bpm=%s segment=%.1fs fps=%.1f rejects=%s",
                color,
                sample.spatialStdDev,
                snapshot.quality,
                snapshot.rejectReason,
                snapshot.signalRms?.let { String.format(Locale.ROOT, "%.3f", it) },
                snapshot.bpm,
                snapshot.elapsedSeconds,
                framesSinceSummary * 1_000.0 / (sample.timestampMs - last).coerceAtLeast(1),
                rejectCounts,
            ),
        )
        lastSummaryAtMs = sample.timestampMs
        framesSinceSummary = 0
        rejectCounts.clear()
    }

    companion object {
        const val TAG = "PpgDiag"
        private const val FRAME_TAG = "PpgFrame"
        private const val SUMMARY_INTERVAL_MS = 1_000L
    }
}
