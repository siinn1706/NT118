package vn.uit.healthos.feature.healthconnect

import vn.uit.healthos.feature.steps.DailyStepEntity
import java.security.MessageDigest
import java.time.Instant

/** Pure-Kotlin input representing a single sample extracted from a Health Connect `HeartRateRecord`. */
data class HcHeartRateInput(
    val recordId: String,
    val originPackageName: String?,
    val lastModifiedTimeMs: Long,
    val sampleTimeMs: Long,
    val beatsPerMinute: Long,
)

/** Validated, deduplicated heart-rate sample ready to pack into a `HealthIngestBatch`. */
data class PreparedHeartRateRecord(
    val externalId: String,
    val externalVersion: Long,
    val bpm: Double,
    val recordedAtIso: String,
    val sourceApp: String,
    val sampleTimeMs: Long,
)

/**
 * Pure-Kotlin anti-duplication, echo-suppression, account-isolation, and batching rules for Phase 6 Health Connect.
 * Zero Android SDK imports so every invariant is 100% JVM unit-testable.
 */
object HealthConnectMerger {

    const val MAX_INGEST_BATCH_SIZE = 500
    const val FOREGROUND_SYNC_MIN_INTERVAL_MS = 5 * 60_000L
    const val HR_LOOKBACK_WINDOW_MS = 24 * 60 * 60_000L
    const val MAX_DAILY_STEPS = 200_000
    const val MIN_HR_BPM = 20L
    const val MAX_HR_BPM = 300L

    /** Closed vocabulary accepted by backend `schemas/devices.py:_HC_RECORD_TYPES`. Never includes "Hydration". */
    val ALLOWED_BACKEND_SCOPES: Set<String> = setOf(
        "Steps",
        "HeartRate",
        "SleepSession",
        "Weight",
        "BloodPressure",
        "ExerciseSession",
    )

    /**
     * Merges on-device pedometer steps with Health Connect aggregated steps using `maxOf` to prevent double counting
     * while keeping `DailyStepEntity` strictly sensor-only.
     */
    fun mergeDailySteps(sensorSteps: Int, healthConnectSteps: Int): Int =
        maxOf(sensorSteps.coerceAtLeast(0), healthConnectSteps.coerceAtLeast(0)).coerceAtMost(MAX_DAILY_STEPS)

    /**
     * Projects today's Health Connect step count into a descending recent-days list (used by HomeViewModel)
     * without mutating Room's `DailyStepEntity` sensor rows.
     */
    fun mergeTodayIntoRecentDays(
        recentDays: List<DailyStepEntity>,
        todayIso: String,
        hcTodaySteps: Int,
        hcUpdatedAtMs: Long,
        limit: Int,
    ): List<DailyStepEntity> {
        val safeHcSteps = hcTodaySteps.coerceIn(0, MAX_DAILY_STEPS)
        if (safeHcSteps <= 0 || limit <= 0) return recentDays

        val existingIndex = recentDays.indexOfFirst { it.date == todayIso }
        return if (existingIndex >= 0) {
            val existing = recentDays[existingIndex]
            val merged = mergeDailySteps(existing.steps, safeHcSteps)
            if (merged == existing.steps) {
                recentDays
            } else {
                recentDays.toMutableList().apply {
                    this[existingIndex] = existing.copy(
                        steps = merged,
                        updatedAtMs = maxOf(existing.updatedAtMs, hcUpdatedAtMs),
                    )
                }
            }
        } else {
            val syntheticToday = DailyStepEntity(
                date = todayIso,
                steps = safeHcSteps,
                lastSensorValue = 0L,
                updatedAtMs = hcUpdatedAtMs,
            )
            (listOf(syntheticToday) + recentDays)
                .sortedByDescending { it.date }
                .take(limit)
        }
    }

    /** True only when the currently signed-in account explicitly opted in to Health Connect on this device. */
    fun isLinkedForCurrentUser(linkedUserId: String?, currentUserId: String?): Boolean =
        !linkedUserId.isNullOrBlank() && linkedUserId == currentUserId

    /** Clamps a read window start to `maxOf(windowStartMs, linkedAtMs)` (never past `nowMs`) for account isolation. */
    fun clampWindowStart(windowStartMs: Long, linkedAtMs: Long, nowMs: Long): Long =
        maxOf(windowStartMs, linkedAtMs).coerceAtMost(nowMs)

    /** Echo suppression: returns true if a Health Connect record originated from HealthOS itself. */
    fun isOwnPackage(originPackageName: String?, ownPackageName: String): Boolean =
        !originPackageName.isNullOrBlank() && originPackageName.equals(ownPackageName, ignoreCase = true)

    /**
     * Generates a deterministic 22-char external ID `hc-hr-<sha16(recordId|sampleTimeMs)>`.
     * Unique per sample within a multi-sample `HeartRateRecord`, and well under the 128-char column limit even after
     * the backend prepends `hc:{device.id}:` (40 chars -> 62 chars total).
     */
    fun heartRateExternalId(recordId: String, sampleTimeMs: Long): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$recordId|$sampleTimeMs".toByteArray(Charsets.UTF_8))
        val hex = StringBuilder(16)
        for (i in 0 until 8) {
            val b = digest[i].toInt() and 0xFF
            hex.append(HEX_DIGITS[b ushr 4])
            hex.append(HEX_DIGITS[b and 0x0F])
        }
        return "hc-hr-$hex"
    }

    /**
     * Filters out own-package echoes, out-of-window timestamps, and out-of-range BPM readings, generates short
     * collision-free `hc-hr-<sha16>` external IDs, sorts chronologically, and deduplicates by external ID.
     */
    fun prepareHeartRateRecords(
        samples: List<HcHeartRateInput>,
        ownPackageName: String,
        minSampleTimeMs: Long,
        maxSampleTimeMs: Long,
    ): List<PreparedHeartRateRecord> {
        if (samples.isEmpty()) return emptyList()

        val byExternalId = LinkedHashMap<String, PreparedHeartRateRecord>()
        samples
            .asSequence()
            .filterNot { isOwnPackage(it.originPackageName, ownPackageName) }
            .filter { it.sampleTimeMs in minSampleTimeMs..maxSampleTimeMs }
            .filter { it.beatsPerMinute in MIN_HR_BPM..MAX_HR_BPM }
            .sortedBy { it.sampleTimeMs }
            .forEach { sample ->
                val externalId = heartRateExternalId(sample.recordId, sample.sampleTimeMs)
                val version = maxOf(sample.lastModifiedTimeMs, sample.sampleTimeMs).coerceAtLeast(0L)
                val sourceApp = sample.originPackageName
                    ?.trim()
                    ?.take(128)
                    .takeUnless { it.isNullOrBlank() }
                    ?: "health_connect"
                val prepared = PreparedHeartRateRecord(
                    externalId = externalId,
                    externalVersion = version,
                    bpm = sample.beatsPerMinute.toDouble(),
                    recordedAtIso = Instant.ofEpochMilli(sample.sampleTimeMs).toString(),
                    sourceApp = sourceApp,
                    sampleTimeMs = sample.sampleTimeMs,
                )
                val existing = byExternalId[externalId]
                if (existing == null || prepared.externalVersion >= existing.externalVersion) {
                    byExternalId[externalId] = prepared
                }
            }

        return byExternalId.values.toList()
    }

    /** Splits prepared records into batches of at most [maxBatchSize] (default 500) to avoid 6 req/min rate limits. */
    fun <T> chunkBatches(items: List<T>, maxBatchSize: Int = MAX_INGEST_BATCH_SIZE): List<List<T>> {
        if (items.isEmpty()) return emptyList()
        return items.chunked(maxBatchSize.coerceAtLeast(1))
    }

    /**
     * Maps granted Health Connect permissions to the closed backend `_HC_RECORD_TYPES` scope list.
     * Deliberately excludes `"Hydration"` because hydration syncs via `MetricIngestPayload(metricType = "hydration_ml")`
     * and the backend rejects `"Hydration"` in `DevicePermissionsBody.scopes`.
     */
    fun mapGrantedPermissionsToBackendScopes(
        grantedPermissions: Set<String>,
        readStepsPermission: String,
        readHeartRatePermission: String,
        writeHeartRatePermission: String,
        readSleepPermission: String,
    ): List<String> = buildList {
        if (readStepsPermission in grantedPermissions) add("Steps")
        if (readHeartRatePermission in grantedPermissions || writeHeartRatePermission in grantedPermissions) {
            add("HeartRate")
        }
        if (readSleepPermission in grantedPermissions) add("SleepSession")
    }

    /** Filters an arbitrary scope list down to the backend's closed `_HC_RECORD_TYPES` vocabulary. */
    fun sanitizeBackendScopes(scopes: Collection<String>): List<String> =
        scopes.asSequence().filter { it in ALLOWED_BACKEND_SCOPES }.distinct().toList()

    /** Returns true when foreground auto-sync is allowed under the 5-minute throttle. */
    fun shouldRunForegroundSync(
        lastSyncAtMs: Long,
        nowMs: Long,
        minIntervalMs: Long = FOREGROUND_SYNC_MIN_INTERVAL_MS,
    ): Boolean {
        if (lastSyncAtMs <= 0L) return true
        val elapsed = nowMs - lastSyncAtMs
        return elapsed < 0L || elapsed >= minIntervalMs
    }

    /**
     * Decides whether `PATCH /v1/devices/{id}/permissions` should be called.
     * Avoids registering a phantom backend device when 0 backend scopes are granted and no device is cached yet,
     * while still PATCHing empty scopes when a cached device exists (out-of-band permission revocation).
     */
    fun shouldSyncDeviceScopes(
        backendScopes: List<String>,
        lastSyncedScopesCsv: String?,
        hasCachedDevice: Boolean,
        force: Boolean,
    ): Boolean {
        if (backendScopes.isEmpty() && !hasCachedDevice) return false
        val scopesCsv = backendScopes.joinToString(",")
        return scopesCsv != lastSyncedScopesCsv || (force && hasCachedDevice)
    }

    /**
     * Decides whether today's aggregated Health Connect step count should be written to DataStore and enqueued to
     * the outbox, preventing 5-minute outbox churn when steps have not changed on an automatic foreground sync.
     */
    fun shouldUpdateAndEnqueueHcSteps(
        sameDayStored: Boolean,
        previousSteps: Int,
        newSteps: Int,
        force: Boolean,
    ): Boolean = !sameDayStored || newSteps != previousSteps || (force && newSteps > 0)

    private const val HEX_DIGITS = "0123456789abcdef"
}
