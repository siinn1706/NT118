package vn.uit.healthos.feature.healthconnect

import android.content.Context
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.changes.UpsertionChange
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.HydrationRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.metadata.Device
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.request.ChangesTokenRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import androidx.health.connect.client.units.Volume
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import vn.uit.healthos.core.data.session.TokenStore
import vn.uit.healthos.core.data.session.UserDataCleanup
import vn.uit.healthos.core.network.ApiResult
import vn.uit.healthos.core.network.apiCall
import vn.uit.healthos.core.network.map
import vn.uit.healthos.feature.coach.CoachTrigger
import vn.uit.healthos.feature.steps.DeviceRegistration
import vn.uit.healthos.feature.steps.DevicesApi
import vn.uit.healthos.feature.steps.HealthIngestBatch
import vn.uit.healthos.feature.steps.HealthRecordIn
import vn.uit.healthos.feature.steps.StepCounterRepository
import vn.uit.healthos.feature.steps.toIngestOutcome
import vn.uit.healthos.feature.widget.WidgetKind
import vn.uit.healthos.feature.widget.WidgetUpdater
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

private val Context.healthConnectDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "healthos_health_connect",
)

/** Cached today's Health Connect aggregated steps kept strictly outside `DailyStepEntity` (sensor-only). */
data class HcTodaySteps(
    val steps: Int = 0,
    val updatedAtMs: Long = 0L,
)

/** Persisted per-account Health Connect opt-in, cursors, and cached today step total. */
data class HealthConnectStoredState(
    val linkedUserId: String? = null,
    val linkedAtMs: Long? = null,
    val lastSyncedHrInstantMs: Long? = null,
    val hrChangesToken: String? = null,
    val lastSyncAtMs: Long? = null,
    val hcTodayStepsDate: String? = null,
    val hcTodaySteps: Int = 0,
    val hcTodayStepsUpdatedAtMs: Long = 0L,
    val lastSyncedScopesCsv: String? = null,
)

sealed interface HealthConnectSyncOutcome {
    data object Skipped : HealthConnectSyncOutcome
    data class Synced(val stepsToday: Int?, val heartRateSamplesUploaded: Int) : HealthConnectSyncOutcome
    data object Failed : HealthConnectSyncOutcome
}

/**
 * Selects cached Health Connect steps for [dateIso] only when [userId] matches the explicitly linked account
 * and the cached date strictly matches [dateIso].
 */
internal fun selectHcTodaySteps(
    stored: HealthConnectStoredState,
    userId: String?,
    dateIso: String,
): HcTodaySteps {
    if (!HealthConnectMerger.isLinkedForCurrentUser(stored.linkedUserId, userId)) {
        return HcTodaySteps()
    }
    if (stored.hcTodayStepsDate != dateIso || stored.hcTodaySteps <= 0) {
        return HcTodaySteps()
    }
    return HcTodaySteps(
        steps = stored.hcTodaySteps,
        updatedAtMs = stored.hcTodayStepsUpdatedAtMs,
    )
}

internal interface HealthConnectStoreGateway {
    val state: Flow<HealthConnectStoredState>
    suspend fun current(): HealthConnectStoredState
    suspend fun setLinked(userId: String, linkedAtMs: Long)
    suspend fun updateTodaySteps(dateIso: String, steps: Int, updatedAtMs: Long)
    suspend fun updateHrCursor(lastSyncedHrInstantMs: Long, changesToken: String?)
    suspend fun updateLastSyncAt(nowMs: Long)
    suspend fun updateLastSyncedScopes(scopesCsv: String)
    suspend fun clear()
}

/**
 * Dedicated DataStore backing [HealthConnectHub] and read by [StepCounterRepository] without introducing any
 * Hilt dependency cycle (`StepCounterRepository -> HealthConnectStore` while `HealthConnectHub -> StepCounterRepository`).
 */
@Singleton
class HealthConnectStore @Inject constructor(
    @param:ApplicationContext private val context: Context,
) : HealthConnectStoreGateway {
    private val dataStore: DataStore<Preferences> get() = context.healthConnectDataStore

    override val state: Flow<HealthConnectStoredState> = dataStore.data
        .catch { e ->
            if (e is IOException) {
                Log.w(TAG, "Health Connect DataStore unreadable", e)
                emit(emptyPreferences())
            } else {
                throw e
            }
        }
        .map { prefs ->
            HealthConnectStoredState(
                linkedUserId = prefs[KEY_LINKED_USER_ID],
                linkedAtMs = prefs[KEY_LINKED_AT_MS],
                lastSyncedHrInstantMs = prefs[KEY_LAST_SYNCED_HR_INSTANT_MS],
                hrChangesToken = prefs[KEY_HR_CHANGES_TOKEN],
                lastSyncAtMs = prefs[KEY_LAST_SYNC_AT_MS],
                hcTodayStepsDate = prefs[KEY_HC_STEPS_DATE],
                hcTodaySteps = (prefs[KEY_HC_STEPS_COUNT] ?: 0).coerceAtLeast(0),
                hcTodayStepsUpdatedAtMs = prefs[KEY_HC_STEPS_UPDATED_AT_MS] ?: 0L,
                lastSyncedScopesCsv = prefs[KEY_LAST_SYNCED_SCOPES],
            )
        }
        .distinctUntilChanged()

    override suspend fun current(): HealthConnectStoredState = state.first()

    /**
     * Emits cached Health Connect steps for [dateIso] ONLY while [userId] matches the explicitly linked account;
     * otherwise emits zero so another account never inherits the previous user's steps.
     */
    fun observeTodaySteps(userId: String?, dateIso: String): Flow<HcTodaySteps> = state
        .map { stored -> selectHcTodaySteps(stored, userId, dateIso) }
        .distinctUntilChanged()

    suspend fun todayStepsSnapshot(userId: String?, dateIso: String): HcTodaySteps =
        selectHcTodaySteps(current(), userId, dateIso)

    override suspend fun setLinked(userId: String, linkedAtMs: Long) {
        dataStore.edit { prefs ->
            if (prefs[KEY_LINKED_USER_ID] == userId && prefs[KEY_LINKED_AT_MS] != null) return@edit
            prefs.clear()
            prefs[KEY_LINKED_USER_ID] = userId
            prefs[KEY_LINKED_AT_MS] = linkedAtMs
        }
    }

    override suspend fun updateTodaySteps(dateIso: String, steps: Int, updatedAtMs: Long) {
        dataStore.edit { prefs ->
            prefs[KEY_HC_STEPS_DATE] = dateIso
            prefs[KEY_HC_STEPS_COUNT] = steps.coerceIn(0, HealthConnectMerger.MAX_DAILY_STEPS)
            prefs[KEY_HC_STEPS_UPDATED_AT_MS] = updatedAtMs
        }
    }

    override suspend fun updateHrCursor(lastSyncedHrInstantMs: Long, changesToken: String?) {
        dataStore.edit { prefs ->
            prefs[KEY_LAST_SYNCED_HR_INSTANT_MS] = lastSyncedHrInstantMs
            if (!changesToken.isNullOrBlank()) {
                prefs[KEY_HR_CHANGES_TOKEN] = changesToken
            } else {
                prefs.remove(KEY_HR_CHANGES_TOKEN)
            }
        }
    }

    override suspend fun updateLastSyncAt(nowMs: Long) {
        dataStore.edit { prefs -> prefs[KEY_LAST_SYNC_AT_MS] = nowMs }
    }

    override suspend fun updateLastSyncedScopes(scopesCsv: String) {
        dataStore.edit { prefs -> prefs[KEY_LAST_SYNCED_SCOPES] = scopesCsv }
    }

    override suspend fun clear() {
        dataStore.edit { it.clear() }
    }

    private companion object {
        const val TAG = "HealthConnectStore"
        val KEY_LINKED_USER_ID = stringPreferencesKey("health_connect_linked_user_id")
        val KEY_LINKED_AT_MS = longPreferencesKey("health_connect_linked_at_ms")
        val KEY_LAST_SYNCED_HR_INSTANT_MS = longPreferencesKey("last_synced_hr_instant_ms")
        val KEY_HR_CHANGES_TOKEN = stringPreferencesKey("hr_changes_token")
        val KEY_LAST_SYNC_AT_MS = longPreferencesKey("last_sync_at_ms")
        val KEY_HC_STEPS_DATE = stringPreferencesKey("hc_today_steps_date")
        val KEY_HC_STEPS_COUNT = intPreferencesKey("hc_today_steps_count")
        val KEY_HC_STEPS_UPDATED_AT_MS = longPreferencesKey("hc_today_steps_updated_at_ms")
        val KEY_LAST_SYNCED_SCOPES = stringPreferencesKey("last_synced_scopes")
    }
}

internal data class HcHeartRateFetchResult(
    val samples: List<HcHeartRateInput>,
    val nextToken: String?,
)

internal data class HeartRateSyncResult(
    val uploadedCount: Int,
    val failed: Boolean,
    val invalidated: Boolean = false,
)

internal interface HealthConnectPlatformGateway {
    val ownPackageName: String
    fun sdkStatus(): Int
    suspend fun readGrantedPermissionsStrict(): Set<String>
    suspend fun aggregateSteps(startMs: Long, endMs: Long): Int
    suspend fun fetchNewHeartRateSamples(
        stored: HealthConnectStoredState,
        linkedAtMs: Long,
        nowMs: Long,
    ): HcHeartRateFetchResult
    suspend fun insertHeartRate(bpm: Long, measuredAtMs: Long)
    suspend fun insertHydration(amountMl: Int, loggedAtMs: Long)
}

internal interface HealthConnectSyncBackend {
    val currentUserIdFlow: Flow<String?>
    suspend fun currentUserId(): String?
    suspend fun cachedDeviceId(): String?
    suspend fun syncPermissions(scopes: List<String>): ApiResult<Unit>
    suspend fun uploadHeartRateBatch(chunk: List<PreparedHeartRateRecord>): ApiResult<Unit>
    suspend fun enqueueTodayStepsSync()
    suspend fun notifyStepsChanged()
}

private class AndroidHealthConnectPlatformGateway(
    private val context: Context,
) : HealthConnectPlatformGateway {
    override val ownPackageName: String get() = context.packageName

    override fun sdkStatus(): Int = runCatching {
        HealthConnectClient.getSdkStatus(context)
    }.getOrDefault(HealthConnectClient.SDK_UNAVAILABLE)

    override suspend fun readGrantedPermissionsStrict(): Set<String> =
        HealthConnectClient.getOrCreate(context)
            .permissionController
            .getGrantedPermissions()
            .intersect(HealthConnectHub.ALL_PERMISSIONS)

    override suspend fun aggregateSteps(startMs: Long, endMs: Long): Int {
        val response = HealthConnectClient.getOrCreate(context).aggregate(
            AggregateRequest(
                metrics = setOf(StepsRecord.COUNT_TOTAL),
                timeRangeFilter = TimeRangeFilter.between(
                    Instant.ofEpochMilli(startMs),
                    Instant.ofEpochMilli(endMs),
                ),
            ),
        )
        return (response[StepsRecord.COUNT_TOTAL] ?: 0L)
            .coerceIn(0L, HealthConnectMerger.MAX_DAILY_STEPS.toLong())
            .toInt()
    }

    override suspend fun fetchNewHeartRateSamples(
        stored: HealthConnectStoredState,
        linkedAtMs: Long,
        nowMs: Long,
    ): HcHeartRateFetchResult {
        val client = HealthConnectClient.getOrCreate(context)
        val (records, nextToken) = fetchNewHeartRateRecords(
            client = client,
            stored = stored,
            linkedAtMs = linkedAtMs,
            nowMs = nowMs,
        )
        val rawSamples = records.flatMap { rec ->
            val recId = rec.metadata.id
            val originPkg = rec.metadata.dataOrigin.packageName
            val lastModMs = rec.metadata.lastModifiedTime.toEpochMilli()
            rec.samples.map { sample ->
                HcHeartRateInput(
                    recordId = recId,
                    originPackageName = originPkg,
                    lastModifiedTimeMs = lastModMs,
                    sampleTimeMs = sample.time.toEpochMilli(),
                    beatsPerMinute = sample.beatsPerMinute,
                )
            }
        }
        return HcHeartRateFetchResult(samples = rawSamples, nextToken = nextToken)
    }

    override suspend fun insertHeartRate(bpm: Long, measuredAtMs: Long) {
        val instant = Instant.ofEpochMilli(measuredAtMs)
        val offset = ZoneId.systemDefault().rules.getOffset(instant)
        val record = HeartRateRecord(
            startTime = instant,
            startZoneOffset = offset,
            endTime = instant.plusSeconds(1),
            endZoneOffset = offset,
            samples = listOf(HeartRateRecord.Sample(time = instant, beatsPerMinute = bpm)),
            metadata = Metadata.activelyRecorded(
                device = Device(type = Device.TYPE_PHONE),
                clientRecordId = "ppg-$measuredAtMs",
                clientRecordVersion = measuredAtMs,
            ),
        )
        HealthConnectClient.getOrCreate(context).insertRecords(listOf(record))
    }

    override suspend fun insertHydration(amountMl: Int, loggedAtMs: Long) {
        val instant = Instant.ofEpochMilli(loggedAtMs)
        val offset = ZoneId.systemDefault().rules.getOffset(instant)
        val record = HydrationRecord(
            startTime = instant,
            startZoneOffset = offset,
            endTime = instant.plusSeconds(1),
            endZoneOffset = offset,
            volume = Volume.milliliters(amountMl.toDouble()),
            metadata = Metadata.manualEntry(
                clientRecordId = "water-$loggedAtMs",
                clientRecordVersion = loggedAtMs,
            ),
        )
        HealthConnectClient.getOrCreate(context).insertRecords(listOf(record))
    }

    private suspend fun fetchNewHeartRateRecords(
        client: HealthConnectClient,
        stored: HealthConnectStoredState,
        linkedAtMs: Long,
        nowMs: Long,
    ): Pair<List<HeartRateRecord>, String?> {
        val existingToken = stored.hrChangesToken
        if (!existingToken.isNullOrBlank()) {
            val changesResult = runCatching { collectHeartRateChanges(client, existingToken) }.getOrNull()
            if (changesResult != null && !changesResult.expired) {
                return changesResult.records to changesResult.nextToken
            }
        }

        // Initial bootstrap or expired token: obtain a fresh token and read clamped [max(last, linkedAt, now-24h), now].
        val freshToken = runCatching {
            client.getChangesToken(ChangesTokenRequest(recordTypes = setOf(HeartRateRecord::class)))
        }.getOrNull()

        val lookbackStart = maxOf(
            stored.lastSyncedHrInstantMs ?: 0L,
            nowMs - HealthConnectMerger.HR_LOOKBACK_WINDOW_MS,
        )
        val startMs = HealthConnectMerger.clampWindowStart(lookbackStart, linkedAtMs, nowMs)
        if (startMs >= nowMs) {
            return emptyList<HeartRateRecord>() to freshToken
        }

        val collected = mutableListOf<HeartRateRecord>()
        var pageToken: String? = null
        var pages = 0
        do {
            val response = client.readRecords(
                ReadRecordsRequest(
                    recordType = HeartRateRecord::class,
                    timeRangeFilter = TimeRangeFilter.between(
                        Instant.ofEpochMilli(startMs),
                        Instant.ofEpochMilli(nowMs),
                    ),
                    pageToken = pageToken,
                ),
            )
            collected += response.records
            pageToken = response.pageToken
            pages++
        } while (pageToken != null && pages < MAX_READ_PAGES)

        return collected to freshToken
    }

    private data class ChangesPageResult(
        val records: List<HeartRateRecord>,
        val nextToken: String?,
        val expired: Boolean,
    )

    private suspend fun collectHeartRateChanges(
        client: HealthConnectClient,
        initialToken: String,
    ): ChangesPageResult {
        val records = mutableListOf<HeartRateRecord>()
        var token = initialToken
        var pages = 0
        while (pages < MAX_READ_PAGES) {
            val response = client.getChanges(token)
            if (response.changesTokenExpired) {
                return ChangesPageResult(emptyList(), nextToken = null, expired = true)
            }
            response.changes.forEach { change ->
                if (change is UpsertionChange && change.record is HeartRateRecord) {
                    records += change.record as HeartRateRecord
                }
            }
            token = response.nextChangesToken
            pages++
            if (!response.hasMore) break
        }
        return ChangesPageResult(records = records, nextToken = token, expired = false)
    }

    private companion object {
        const val MAX_READ_PAGES = 5
    }
}

private class AndroidHealthConnectSyncBackend(
    private val tokenStore: TokenStore,
    private val deviceRegistration: DeviceRegistration,
    private val devicesApi: DevicesApi,
    private val json: Json,
    private val stepCounterRepository: StepCounterRepository,
    private val widgetUpdater: WidgetUpdater,
    private val coachTrigger: CoachTrigger,
) : HealthConnectSyncBackend {
    override val currentUserIdFlow: Flow<String?> = tokenStore.tokens
        .map { it?.userId }
        .distinctUntilChanged()

    override suspend fun currentUserId(): String? = tokenStore.current()?.userId

    override suspend fun cachedDeviceId(): String? = deviceRegistration.cachedDeviceId()

    override suspend fun syncPermissions(scopes: List<String>): ApiResult<Unit> =
        deviceRegistration.syncPermissions(scopes)

    override suspend fun uploadHeartRateBatch(chunk: List<PreparedHeartRateRecord>): ApiResult<Unit> {
        val batch = HealthIngestBatch(
            provider = "health_connect",
            records = chunk.map { item ->
                HealthRecordIn(
                    externalId = item.externalId,
                    externalVersion = item.externalVersion,
                    metricType = "heart_rate",
                    value = item.bpm,
                    unit = "bpm",
                    recordedAt = item.recordedAtIso,
                    source = "health_connect",
                    sourceApp = item.sourceApp,
                )
            },
        )
        val idempotencyKey = UUID.randomUUID().toString()
        val firstDeviceId = when (val reg = deviceRegistration.getOrRegisterDeviceId()) {
            is ApiResult.Success -> reg.data
            is ApiResult.Failure -> return reg
        }
        val first = apiCall(json) {
            devicesApi.ingest(
                deviceId = firstDeviceId,
                idempotencyKey = idempotencyKey,
                body = batch,
            )
        }.toIngestOutcome()
        if (first is ApiResult.Failure && first.error.httpStatus == 404) {
            deviceRegistration.invalidate(firstDeviceId)
            val secondDeviceId = when (val reg = deviceRegistration.getOrRegisterDeviceId()) {
                is ApiResult.Success -> reg.data
                is ApiResult.Failure -> return reg
            }
            return apiCall(json) {
                devicesApi.ingest(
                    deviceId = secondDeviceId,
                    idempotencyKey = UUID.randomUUID().toString(),
                    body = batch,
                )
            }.toIngestOutcome()
        }
        return first
    }

    override suspend fun enqueueTodayStepsSync() {
        stepCounterRepository.enqueueTodaySync()
    }

    override suspend fun notifyStepsChanged() {
        widgetUpdater.update(WidgetKind.STEP_DEPENDENT)
        coachTrigger.poke()
    }
}

/**
 * Selective 2-way Health Connect Hub (foreground-only, zero background-read permissions):
 * - Strictly gated on per-account opt-in (`healthConnectLinkedUserId == currentUserId`) and `linkedAtMs`.
 * - Serializes link/unlink/cleanup and sync operations with a mutex and monotonic link generation counter so
 *   account switches, unlinks, and sign-outs invalidate in-flight syncs before any DataStore or outbox write.
 * - Reads aggregated `StepsRecord.COUNT_TOTAL` into [HealthConnectStore] (never into `DailyStepEntity`).
 * - Reads third-party `HeartRateRecord` samples incrementally via `ChangesToken` / `lastSyncedHrInstantMs`,
 *   filters out own-package echoes, generates 22-char `hc-hr-<sha16>` external IDs, and uploads batches of up to 500
 *   via `DevicesApi.ingest(...)`.
 * - Syncs granted device scopes (`Steps`, `HeartRate`, `SleepSession` — never `Hydration`) via
 *   `PATCH /v1/devices/{id}/permissions`.
 * - Performs best-effort, non-blocking write-backs for camera PPG heart rate and hydration entries.
 */
@Singleton
class HealthConnectHub internal constructor(
    private val store: HealthConnectStoreGateway,
    private val platform: HealthConnectPlatformGateway,
    private val backend: HealthConnectSyncBackend,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zoneProvider: () -> ZoneId = ZoneId::systemDefault,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        store: HealthConnectStore,
        tokenStore: TokenStore,
        deviceRegistration: DeviceRegistration,
        devicesApi: DevicesApi,
        json: Json,
        stepCounterRepository: StepCounterRepository,
        widgetUpdater: WidgetUpdater,
        coachTrigger: CoachTrigger,
    ) : this(
        store = store,
        platform = AndroidHealthConnectPlatformGateway(context),
        backend = AndroidHealthConnectSyncBackend(
            tokenStore = tokenStore,
            deviceRegistration = deviceRegistration,
            devicesApi = devicesApi,
            json = json,
            stepCounterRepository = stepCounterRepository,
            widgetUpdater = widgetUpdater,
            coachTrigger = coachTrigger,
        ),
    )

    private val syncMutex = Mutex()
    private val linkGeneration = AtomicLong(0L)
    private val pendingLinkMutations = AtomicInteger(0)
    @Volatile
    private var lastAutoSyncAtMs: Long = 0L

    val storedState: Flow<HealthConnectStoredState> get() = store.state

    val currentUserId: Flow<String?> get() = backend.currentUserIdFlow

    fun sdkStatus(): Int = platform.sdkStatus()

    fun isAvailable(): Boolean = sdkStatus() == HealthConnectClient.SDK_AVAILABLE

    suspend fun grantedPermissions(): Set<String> {
        if (!isAvailable()) return emptySet()
        return runCatching {
            platform.readGrantedPermissionsStrict()
        }.getOrDefault(emptySet())
    }

    suspend fun isLinkedForCurrentUser(): Boolean = activeLink() != null

    /** Pushes updated backend scopes if the user changed Health Connect permissions out-of-band in Android Settings. */
    suspend fun syncPermissionsIfChanged() {
        syncMutex.withLock {
            if (pendingLinkMutations.get() > 0) return@withLock
            val startGeneration = linkGeneration.get()
            val link = activeLink() ?: return@withLock
            val granted = grantedPermissions()
            syncDeviceScopesIfNeeded(
                granted = granted,
                stored = link.stored,
                force = false,
                startGeneration = startGeneration,
                expectedUserId = link.userId,
            )
        }
    }

    /** Enables or disables Health Connect sync strictly for the currently signed-in account. */
    suspend fun setLinked(enabled: Boolean): Boolean {
        pendingLinkMutations.incrementAndGet()
        linkGeneration.incrementAndGet()
        try {
            return syncMutex.withLock {
                linkGeneration.incrementAndGet()
                val userId = backend.currentUserId() ?: return@withLock false
                if (enabled) {
                    store.setLinked(userId = userId, linkedAtMs = clock())
                    true
                } else {
                    lastAutoSyncAtMs = 0L
                    store.clear()
                    backend.notifyStepsChanged()
                    true
                }
            }
        } finally {
            pendingLinkMutations.decrementAndGet()
        }
    }

    /** Foreground sync invoked from `MainActivity.onStart()`, throttled to at most once every 5 minutes. */
    suspend fun syncForegroundIfNeeded(nowMs: Long = clock()): HealthConnectSyncOutcome {
        return syncMutex.withLock {
            if (pendingLinkMutations.get() > 0) return@withLock HealthConnectSyncOutcome.Skipped
            val startGeneration = linkGeneration.get()
            val link = activeLink() ?: return@withLock HealthConnectSyncOutcome.Skipped
            val lastCheck = maxOf(lastAutoSyncAtMs, link.stored.lastSyncAtMs ?: 0L)
            if (!HealthConnectMerger.shouldRunForegroundSync(lastCheck, nowMs)) {
                return@withLock HealthConnectSyncOutcome.Skipped
            }
            syncInternal(link = link, startGeneration = startGeneration, force = false, nowMs = nowMs)
        }
    }

    /** Immediate manual sync invoked from Settings ("Đồng bộ ngay") or right after permission changes. */
    suspend fun syncNow(nowMs: Long = clock()): HealthConnectSyncOutcome {
        return syncMutex.withLock {
            if (pendingLinkMutations.get() > 0) return@withLock HealthConnectSyncOutcome.Skipped
            val startGeneration = linkGeneration.get()
            val link = activeLink() ?: return@withLock HealthConnectSyncOutcome.Skipped
            syncInternal(link = link, startGeneration = startGeneration, force = true, nowMs = nowMs)
        }
    }

    /**
     * Best-effort non-blocking write-back of a verified camera PPG heart rate reading to Health Connect.
     * Never throws; silently skips unless the current account opted in and granted `WRITE_HEART_RATE`.
     */
    suspend fun writeHeartRate(bpm: Int, measuredAtMs: Long) {
        try {
            val startGeneration = linkGeneration.get()
            val link = activeLink() ?: return
            if (WRITE_HEART_RATE !in grantedPermissions()) return
            if (!isSyncStillValid(startGeneration, link.userId)) return
            val safeBpm = bpm.toLong().coerceIn(HealthConnectMerger.MIN_HR_BPM, HealthConnectMerger.MAX_HR_BPM)
            platform.insertHeartRate(safeBpm, measuredAtMs)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Best-effort Health Connect heart-rate write failed", e)
        }
    }

    /**
     * Best-effort non-blocking write-back of a logged hydration entry to Health Connect.
     * Never throws; silently skips unless the current account opted in and granted `WRITE_HYDRATION`.
     */
    suspend fun writeHydration(amountMl: Int, loggedAtMs: Long = clock()) {
        try {
            if (amountMl <= 0) return
            val startGeneration = linkGeneration.get()
            val link = activeLink() ?: return
            if (WRITE_HYDRATION !in grantedPermissions()) return
            if (!isSyncStillValid(startGeneration, link.userId)) return
            platform.insertHydration(amountMl, loggedAtMs)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Best-effort Health Connect hydration write failed", e)
        }
    }

    /** Clears all persisted Health Connect opt-in state, cursors, and cached HC steps on sign-out / account switch. */
    suspend fun clear() {
        pendingLinkMutations.incrementAndGet()
        linkGeneration.incrementAndGet()
        try {
            syncMutex.withLock {
                linkGeneration.incrementAndGet()
                lastAutoSyncAtMs = 0L
                store.clear()
            }
        } finally {
            pendingLinkMutations.decrementAndGet()
        }
    }

    /** Invalidates any in-flight sync when a session expires without discarding same-user opt-in preferences. */
    internal fun onSessionEnded() {
        linkGeneration.incrementAndGet()
        lastAutoSyncAtMs = 0L
    }

    private data class ActiveLink(
        val userId: String,
        val linkedAtMs: Long,
        val stored: HealthConnectStoredState,
    )

    private data class StepReadResult(
        val steps: Int?,
        val stillValid: Boolean,
    )

    private suspend fun activeLink(): ActiveLink? {
        if (!isAvailable()) return null
        val userId = backend.currentUserId() ?: return null
        val stored = store.current()
        if (!HealthConnectMerger.isLinkedForCurrentUser(stored.linkedUserId, userId)) return null
        val linkedAtMs = stored.linkedAtMs ?: return null
        return ActiveLink(userId = userId, linkedAtMs = linkedAtMs, stored = stored)
    }

    private suspend fun isSyncStillValid(startGeneration: Long, expectedUserId: String): Boolean {
        if (pendingLinkMutations.get() > 0) return false
        if (linkGeneration.get() != startGeneration) return false
        return activeLink()?.userId == expectedUserId
    }

    private suspend fun syncInternal(
        link: ActiveLink,
        startGeneration: Long,
        force: Boolean,
        nowMs: Long,
    ): HealthConnectSyncOutcome {
        return try {
            if (!isSyncStillValid(startGeneration, link.userId)) {
                return HealthConnectSyncOutcome.Skipped
            }
            val granted = platform.readGrantedPermissionsStrict()
            if (!isSyncStillValid(startGeneration, link.userId)) {
                return HealthConnectSyncOutcome.Skipped
            }

            if (
                !syncDeviceScopesIfNeeded(
                    granted = granted,
                    stored = link.stored,
                    force = force,
                    startGeneration = startGeneration,
                    expectedUserId = link.userId,
                )
            ) {
                return HealthConnectSyncOutcome.Skipped
            }

            val canReadSteps = READ_STEPS in granted
            val canReadHeartRate = READ_HEART_RATE in granted
            if (!canReadSteps && !canReadHeartRate) {
                return HealthConnectSyncOutcome.Skipped
            }

            var stepsToday: Int? = null
            if (canReadSteps) {
                val stepsResult = readAndCacheTodaySteps(
                    link = link,
                    startGeneration = startGeneration,
                    force = force,
                    nowMs = nowMs,
                )
                if (!stepsResult.stillValid) {
                    return HealthConnectSyncOutcome.Skipped
                }
                stepsToday = stepsResult.steps
            }

            var uploadedHr = 0
            if (canReadHeartRate) {
                val hrResult = readAndBatchUploadHeartRate(
                    link = link,
                    startGeneration = startGeneration,
                    nowMs = nowMs,
                )
                if (hrResult.invalidated) {
                    return HealthConnectSyncOutcome.Skipped
                }
                if (hrResult.failed) {
                    return HealthConnectSyncOutcome.Failed
                }
                uploadedHr = hrResult.uploadedCount
            }

            if (!isSyncStillValid(startGeneration, link.userId)) {
                return HealthConnectSyncOutcome.Skipped
            }
            store.updateLastSyncAt(nowMs)
            if (!isSyncStillValid(startGeneration, link.userId)) {
                return HealthConnectSyncOutcome.Skipped
            }
            lastAutoSyncAtMs = nowMs
            HealthConnectSyncOutcome.Synced(stepsToday = stepsToday, heartRateSamplesUploaded = uploadedHr)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Health Connect sync failed", e)
            HealthConnectSyncOutcome.Failed
        }
    }

    private suspend fun syncDeviceScopesIfNeeded(
        granted: Set<String>,
        stored: HealthConnectStoredState,
        force: Boolean,
        startGeneration: Long,
        expectedUserId: String,
    ): Boolean {
        val backendScopes = HealthConnectMerger.mapGrantedPermissionsToBackendScopes(
            grantedPermissions = granted,
            readStepsPermission = READ_STEPS,
            readHeartRatePermission = READ_HEART_RATE,
            writeHeartRatePermission = WRITE_HEART_RATE,
            readSleepPermission = READ_SLEEP,
        )
        val hasCachedDevice = backend.cachedDeviceId() != null
        if (
            !HealthConnectMerger.shouldSyncDeviceScopes(
                backendScopes = backendScopes,
                lastSyncedScopesCsv = stored.lastSyncedScopesCsv,
                hasCachedDevice = hasCachedDevice,
                force = force,
            )
        ) {
            return isSyncStillValid(startGeneration, expectedUserId)
        }

        if (!isSyncStillValid(startGeneration, expectedUserId)) return false
        val scopesCsv = backendScopes.joinToString(",")
        val res = backend.syncPermissions(backendScopes)
        if (!isSyncStillValid(startGeneration, expectedUserId)) return false
        if (res is ApiResult.Success) {
            store.updateLastSyncedScopes(scopesCsv)
        }
        return true
    }

    private suspend fun readAndCacheTodaySteps(
        link: ActiveLink,
        startGeneration: Long,
        force: Boolean,
        nowMs: Long,
    ): StepReadResult {
        val zone = zoneProvider()
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        val todayIso = today.toString()
        val startOfTodayMs = today.atStartOfDay(zone).toInstant().toEpochMilli()
        val startMs = HealthConnectMerger.clampWindowStart(startOfTodayMs, link.linkedAtMs, nowMs)
        val hcSteps = if (startMs < nowMs) {
            platform.aggregateSteps(startMs = startMs, endMs = nowMs)
        } else {
            0
        }

        if (!isSyncStillValid(startGeneration, link.userId)) {
            return StepReadResult(steps = null, stillValid = false)
        }

        val sameDayStored = link.stored.hcTodayStepsDate == todayIso
        val previousSteps = if (sameDayStored) link.stored.hcTodaySteps else 0
        if (
            HealthConnectMerger.shouldUpdateAndEnqueueHcSteps(
                sameDayStored = sameDayStored,
                previousSteps = previousSteps,
                newSteps = hcSteps,
                force = force,
            )
        ) {
            if (!isSyncStillValid(startGeneration, link.userId)) {
                return StepReadResult(steps = null, stillValid = false)
            }
            store.updateTodaySteps(dateIso = todayIso, steps = hcSteps, updatedAtMs = nowMs)
            if (hcSteps > 0) {
                if (!isSyncStillValid(startGeneration, link.userId)) {
                    return StepReadResult(steps = null, stillValid = false)
                }
                backend.enqueueTodayStepsSync()
            }
        }
        if (hcSteps != previousSteps) {
            if (!isSyncStillValid(startGeneration, link.userId)) {
                return StepReadResult(steps = null, stillValid = false)
            }
            backend.notifyStepsChanged()
        }
        return StepReadResult(steps = hcSteps, stillValid = true)
    }

    private suspend fun readAndBatchUploadHeartRate(
        link: ActiveLink,
        startGeneration: Long,
        nowMs: Long,
    ): HeartRateSyncResult {
        val fetched = platform.fetchNewHeartRateSamples(
            stored = link.stored,
            linkedAtMs = link.linkedAtMs,
            nowMs = nowMs,
        )
        if (!isSyncStillValid(startGeneration, link.userId)) {
            return HeartRateSyncResult(uploadedCount = 0, failed = false, invalidated = true)
        }

        val prepared = HealthConnectMerger.prepareHeartRateRecords(
            samples = fetched.samples,
            ownPackageName = platform.ownPackageName,
            minSampleTimeMs = link.linkedAtMs,
            maxSampleTimeMs = nowMs + FUTURE_SKEW_GUARD_MS,
        )

        if (prepared.isEmpty()) {
            if (!isSyncStillValid(startGeneration, link.userId)) {
                return HeartRateSyncResult(uploadedCount = 0, failed = false, invalidated = true)
            }
            store.updateHrCursor(lastSyncedHrInstantMs = nowMs, changesToken = fetched.nextToken)
            return HeartRateSyncResult(uploadedCount = 0, failed = false)
        }

        var uploadedCount = 0
        var lastSucceededSampleMs: Long? = null
        val chunks = HealthConnectMerger.chunkBatches(prepared, HealthConnectMerger.MAX_INGEST_BATCH_SIZE)
        for (chunk in chunks) {
            if (!isSyncStillValid(startGeneration, link.userId)) {
                return HeartRateSyncResult(uploadedCount = uploadedCount, failed = false, invalidated = true)
            }
            val batchResult = try {
                backend.uploadHeartRateBatch(chunk)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Heart rate batch ingest failed with exception; retaining cursor for retry", e)
                null
            }
            if (batchResult !is ApiResult.Success) {
                if (batchResult is ApiResult.Failure) {
                    Log.w(TAG, "Heart rate batch ingest failed (${batchResult.error.code}); retaining cursor for retry")
                }
                if (!isSyncStillValid(startGeneration, link.userId)) {
                    return HeartRateSyncResult(uploadedCount = uploadedCount, failed = false, invalidated = true)
                }
                if (lastSucceededSampleMs != null) {
                    val advancedCursorMs = maxOf(link.stored.lastSyncedHrInstantMs ?: 0L, lastSucceededSampleMs)
                    store.updateHrCursor(
                        lastSyncedHrInstantMs = advancedCursorMs,
                        changesToken = link.stored.hrChangesToken,
                    )
                }
                return HeartRateSyncResult(uploadedCount = uploadedCount, failed = true)
            }
            uploadedCount += chunk.size
            val chunkMaxMs = chunk.maxOf { it.sampleTimeMs }
            lastSucceededSampleMs = maxOf(lastSucceededSampleMs ?: chunkMaxMs, chunkMaxMs)
        }

        if (!isSyncStillValid(startGeneration, link.userId)) {
            return HeartRateSyncResult(uploadedCount = uploadedCount, failed = false, invalidated = true)
        }
        val newestSampleMs = prepared.maxOf { it.sampleTimeMs }
        store.updateHrCursor(
            lastSyncedHrInstantMs = maxOf(newestSampleMs, nowMs),
            changesToken = fetched.nextToken,
        )
        return HeartRateSyncResult(uploadedCount = uploadedCount, failed = false)
    }

    companion object {
        private const val TAG = "HealthConnectHub"
        private const val FUTURE_SKEW_GUARD_MS = 60_000L

        val READ_SLEEP: String = HealthPermission.getReadPermission(SleepSessionRecord::class)
        val READ_STEPS: String = HealthPermission.getReadPermission(StepsRecord::class)
        val READ_HEART_RATE: String = HealthPermission.getReadPermission(HeartRateRecord::class)
        val WRITE_HEART_RATE: String = HealthPermission.getWritePermission(HeartRateRecord::class)
        val WRITE_HYDRATION: String = HealthPermission.getWritePermission(HydrationRecord::class)

        /** Exactly 5 foreground-only permissions — never requests `READ_HEALTH_DATA_IN_BACKGROUND`. */
        val ALL_PERMISSIONS: Set<String> = setOf(
            READ_SLEEP,
            READ_STEPS,
            READ_HEART_RATE,
            WRITE_HEART_RATE,
            WRITE_HYDRATION,
        )
    }
}

@Module
@InstallIn(SingletonComponent::class)
object HealthConnectCleanupModule {
    @Provides
    @IntoSet
    fun provideHealthConnectCleanup(hub: HealthConnectHub): UserDataCleanup =
        object : UserDataCleanup {
            override suspend fun clear() = hub.clear()
            override suspend fun onSessionEnded() = hub.onSessionEnded()
        }
}
