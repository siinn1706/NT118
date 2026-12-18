package vn.uit.healthos.feature.steps

import android.content.Context
import android.provider.Settings
import androidx.core.content.edit
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import vn.uit.healthos.core.data.outbox.OutboxRepository
import vn.uit.healthos.core.data.session.TokenStore
import vn.uit.healthos.core.time.localDayTicker
import vn.uit.healthos.feature.coach.CoachTrigger
import vn.uit.healthos.feature.healthconnect.HcTodaySteps
import vn.uit.healthos.feature.healthconnect.HealthConnectMerger
import vn.uit.healthos.feature.healthconnect.HealthConnectStore
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

internal interface StepAnchorStore {
    fun bootCount(): Long?
    fun needsReanchor(): Boolean
    fun saveAnchor(bootCount: Long?)
    fun markNeedsReanchor()
    fun clear()
}

private class SharedPrefsStepAnchorStore(
    private val context: Context,
) : StepAnchorStore {
    private val prefs by lazy(LazyThreadSafetyMode.NONE) {
        context.getSharedPreferences(ANCHOR_PREFS_NAME, Context.MODE_PRIVATE)
    }

    override fun bootCount(): Long? =
        if (prefs.contains(KEY_BOOT_COUNT)) {
            prefs.getLong(KEY_BOOT_COUNT, -1L).takeIf { it >= 0L }
        } else {
            null
        }

    override fun needsReanchor(): Boolean = prefs.getBoolean(KEY_NEEDS_REANCHOR, false)

    override fun saveAnchor(bootCount: Long?) {
        prefs.edit {
            if (bootCount != null && bootCount >= 0L) {
                putLong(KEY_BOOT_COUNT, bootCount)
            } else {
                remove(KEY_BOOT_COUNT)
            }
            remove(KEY_LEGACY_BOOT_EPOCH_MS)
            putBoolean(KEY_NEEDS_REANCHOR, false)
        }
    }

    override fun markNeedsReanchor() {
        prefs.edit {
            putBoolean(KEY_NEEDS_REANCHOR, true)
            remove(KEY_BOOT_COUNT)
            remove(KEY_LEGACY_BOOT_EPOCH_MS)
        }
    }

    override fun clear() {
        prefs.edit { clear() }
    }

    private companion object {
        const val ANCHOR_PREFS_NAME = "healthos_step_anchor"
        const val KEY_BOOT_COUNT = "boot_count"
        const val KEY_LEGACY_BOOT_EPOCH_MS = "boot_epoch_ms"
        const val KEY_NEEDS_REANCHOR = "needs_reanchor"
    }
}

private fun readDeviceBootCount(context: Context): Long =
    runCatching {
        Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1).toLong()
    }.getOrDefault(-1L)

@Singleton
class StepCounterRepository internal constructor(
    private val dao: DailyStepDao,
    private val anchorStore: StepAnchorStore,
    private val enqueueMetric: suspend (payload: MetricIngestPayload, dedupeKey: String) -> Unit,
    private val hcStepsSnapshot: suspend (userId: String?, dateIso: String) -> HcTodaySteps,
    private val observeHcSteps: (userId: String?, dateIso: String) -> Flow<HcTodaySteps>,
    private val currentUserId: suspend () -> String?,
    private val observeUserId: () -> Flow<String?>,
    private val onCoachPoke: () -> Unit,
    private val schedulePeriodicWork: () -> Unit,
    private val cancelPeriodicWork: () -> Unit,
    private val bootCountProvider: () -> Long,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zoneProvider: () -> ZoneId = ZoneId::systemDefault,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        dao: DailyStepDao,
        outboxRepository: OutboxRepository,
        workManager: WorkManager,
        coachTrigger: CoachTrigger,
        healthConnectStore: HealthConnectStore,
        tokenStore: TokenStore,
    ) : this(
        dao = dao,
        anchorStore = SharedPrefsStepAnchorStore(context),
        enqueueMetric = { payload, dedupeKey ->
            outboxRepository.enqueue(
                type = OUTBOX_TYPE_METRIC_INGEST,
                payload = payload,
                serializer = MetricIngestPayload.serializer(),
                dedupeKey = dedupeKey,
            )
        },
        hcStepsSnapshot = healthConnectStore::todayStepsSnapshot,
        observeHcSteps = healthConnectStore::observeTodaySteps,
        currentUserId = { tokenStore.current()?.userId },
        observeUserId = { tokenStore.tokens.map { it?.userId }.distinctUntilChanged() },
        onCoachPoke = coachTrigger::poke,
        schedulePeriodicWork = {
            val request = PeriodicWorkRequestBuilder<StepSyncWorker>(15, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            workManager.enqueueUniquePeriodicWork(
                StepSyncWorker.UNIQUE_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        },
        cancelPeriodicWork = { workManager.cancelUniqueWork(StepSyncWorker.UNIQUE_NAME) },
        bootCountProvider = { readDeviceBootCount(context) },
    )

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeRecentDays(limit: Int = 7): Flow<List<DailyStepEntity>> =
        combine(
            localDayTicker(),
            observeUserId(),
        ) { day, userId -> day.toString() to userId }
            .flatMapLatest { (todayIso, userId) ->
                combine(
                    dao.observeRecent(limit),
                    observeHcSteps(userId, todayIso),
                ) { recentDays, hcToday ->
                    HealthConnectMerger.mergeTodayIntoRecentDays(
                        recentDays = recentDays,
                        todayIso = todayIso,
                        hcTodaySteps = hcToday.steps,
                        hcUpdatedAtMs = hcToday.updatedAtMs,
                        limit = limit,
                    )
                }
            }
            .distinctUntilChanged()

    /**
     * Steps for today merged via `maxOf(sensorSteps, hcAggregatedSteps)` without writing Health Connect steps into
     * sensor-only `DailyStepEntity`. Switches to the new day's count at local midnight.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeTodaySteps(): Flow<Int> =
        combine(
            localDayTicker(),
            observeUserId(),
        ) { day, userId -> day.toString() to userId }
            .flatMapLatest { (todayIso, userId) ->
                combine(
                    dao.observeDay(todayIso).map { it?.steps ?: 0 },
                    observeHcSteps(userId, todayIso),
                ) { sensorSteps, hcToday ->
                    HealthConnectMerger.mergeDailySteps(sensorSteps, hcToday.steps)
                }
            }
            .distinctUntilChanged()

    /** Sensor readings are read-modify-write on the same row, so they must apply strictly in arrival order. */
    private val readingMutex = Mutex()

    suspend fun onSensorCounterReading(rawCounterValue: Long, nowMs: Long = clock()): DailyStepEntity {
        val (updated, finishedDay, crossedCoachThreshold) = readingMutex.withLock {
            val today = dateIsoFor(nowMs)
            val existingToday = dao.getDay(today)
            val latest = dao.observeRecent(1).first().firstOrNull()
            val currentBootCount = bootCountProvider().takeIf { it >= 0L }
            val previousBootCount = anchorStore.bootCount()
            val needsReanchor = anchorStore.needsReanchor()
            val updated = StepDeltaCalculator.applySensorReading(
                todayDate = today,
                newRawCounter = rawCounterValue,
                existingToday = existingToday,
                latestOverall = latest,
                nowMs = nowMs,
                previousBootCount = previousBootCount,
                currentBootCount = currentBootCount,
                reanchorBaseline = needsReanchor,
            )
            dao.upsert(updated)
            anchorStore.saveAnchor(currentBootCount)
            val prevSteps = existingToday?.steps ?: 0
            val crossed = (updated.steps / COACH_STEP_POKE_BUCKET) != (prevSteps / COACH_STEP_POKE_BUCKET)
            Triple(updated, latest?.date?.takeIf { existingToday == null && it != today }, crossed)
        }
        // First reading of a new day: upload the final count of the day that just ended, preserving HC merge.
        if (finishedDay != null) enqueueDaySync(finishedDay, includeHealthConnect = true)
        if (crossedCoachThreshold) onCoachPoke()
        return updated
    }

    suspend fun enqueueTodaySync() = enqueueDaySync(dateIsoFor(clock()), includeHealthConnect = true)

    /**
     * Marks the hardware sensor anchor stale on sign-out so steps walked while signed out are never credited
     * even when the same user signs back in on the same day.
     */
    suspend fun markReanchorOnNextReading() = readingMutex.withLock {
        anchorStore.markNeedsReanchor()
    }

    /**
     * Called when a different account signs in on this phone. The pedometer history belongs to the previous account,
     * and so does the sensor anchor: dropping both makes the next reading start the new account's day at zero, so
     * only steps taken after sign-in are counted and synced for it.
     */
    suspend fun resetForNewAccount() = readingMutex.withLock {
        dao.deleteAll()
        anchorStore.clear()
    }

    /** Queues the day's total; a newer total for the same day replaces any still-pending one. */
    private suspend fun enqueueDaySync(date: String, includeHealthConnect: Boolean = false) {
        val entity = dao.getDay(date)
        val hcSnapshot = if (includeHealthConnect) {
            hcStepsSnapshot(currentUserId(), date)
        } else {
            null
        }
        val mergedSteps = HealthConnectMerger.mergeDailySteps(
            sensorSteps = entity?.steps ?: 0,
            healthConnectSteps = hcSnapshot?.steps ?: 0,
        )
        if (mergedSteps <= 0) return
        val updatedAtMs = maxOf(entity?.updatedAtMs ?: 0L, hcSnapshot?.updatedAtMs ?: 0L)
            .takeIf { it > 0L }
            ?: clock()
        val prefix = "steps-$date"
        enqueueMetric(
            MetricIngestPayload(
                externalIdPrefix = prefix,
                metricType = "steps",
                value = mergedSteps.toDouble(),
                unit = "steps",
                recordedAtIso = Instant.ofEpochMilli(updatedAtMs).toString(),
                versionMs = updatedAtMs,
            ),
            prefix,
        )
    }

    fun schedulePeriodicSync() = schedulePeriodicWork()

    fun cancelPeriodicSync() = cancelPeriodicWork()

    private fun dateIsoFor(epochMs: Long): String =
        Instant.ofEpochMilli(epochMs).atZone(zoneProvider()).toLocalDate().toString()

    private companion object {
        const val COACH_STEP_POKE_BUCKET = 500
    }
}

@HiltWorker
class StepSyncWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val repository: StepCounterRepository,
    private val tokenStore: TokenStore,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        if (tokenStore.current() == null) return Result.success()
        repository.enqueueTodaySync()
        return Result.success()
    }

    companion object {
        const val UNIQUE_NAME = "healthos_step_sync"
    }
}
