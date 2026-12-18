package vn.uit.healthos.feature.steps

import android.content.Context
import android.os.SystemClock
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
import vn.uit.healthos.feature.healthconnect.HealthConnectMerger
import vn.uit.healthos.feature.healthconnect.HealthConnectStore
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class StepCounterRepository @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val dao: DailyStepDao,
    private val outboxRepository: OutboxRepository,
    private val workManager: WorkManager,
    private val coachTrigger: CoachTrigger,
    private val healthConnectStore: HealthConnectStore,
    private val tokenStore: TokenStore,
) {
    private val anchorPrefs by lazy(LazyThreadSafetyMode.NONE) {
        context.getSharedPreferences(ANCHOR_PREFS_NAME, Context.MODE_PRIVATE)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeRecentDays(limit: Int = 7): Flow<List<DailyStepEntity>> =
        combine(
            localDayTicker(),
            tokenStore.tokens.map { it?.userId }.distinctUntilChanged(),
        ) { day, userId -> day.toString() to userId }
            .flatMapLatest { (todayIso, userId) ->
                combine(
                    dao.observeRecent(limit),
                    healthConnectStore.observeTodaySteps(userId, todayIso),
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
            tokenStore.tokens.map { it?.userId }.distinctUntilChanged(),
        ) { day, userId -> day.toString() to userId }
            .flatMapLatest { (todayIso, userId) ->
                combine(
                    dao.observeDay(todayIso).map { it?.steps ?: 0 },
                    healthConnectStore.observeTodaySteps(userId, todayIso),
                ) { sensorSteps, hcToday ->
                    HealthConnectMerger.mergeDailySteps(sensorSteps, hcToday.steps)
                }
            }
            .distinctUntilChanged()

    /** Sensor readings are read-modify-write on the same row, so they must apply strictly in arrival order. */
    private val readingMutex = Mutex()

    suspend fun onSensorCounterReading(rawCounterValue: Long, nowMs: Long = System.currentTimeMillis()): DailyStepEntity {
        val (updated, finishedDay, crossedCoachThreshold) = readingMutex.withLock {
            val today = todayIso()
            val existingToday = dao.getDay(today)
            val latest = dao.observeRecent(1).first().firstOrNull()
            val currentBootEpochMs = nowMs - SystemClock.elapsedRealtime()
            val previousBootEpochMs = if (anchorPrefs.contains(KEY_BOOT_EPOCH_MS)) {
                anchorPrefs.getLong(KEY_BOOT_EPOCH_MS, 0L)
            } else {
                null
            }
            val needsReanchor = anchorPrefs.getBoolean(KEY_NEEDS_REANCHOR, false)
            val updated = StepDeltaCalculator.applySensorReading(
                todayDate = today,
                newRawCounter = rawCounterValue,
                existingToday = existingToday,
                latestOverall = latest,
                nowMs = nowMs,
                previousBootEpochMs = previousBootEpochMs,
                currentBootEpochMs = currentBootEpochMs,
                reanchorBaseline = needsReanchor,
            )
            dao.upsert(updated)
            anchorPrefs.edit {
                putLong(KEY_BOOT_EPOCH_MS, currentBootEpochMs)
                putBoolean(KEY_NEEDS_REANCHOR, false)
            }
            val prevSteps = existingToday?.steps ?: 0
            val crossed = (updated.steps / COACH_STEP_POKE_BUCKET) != (prevSteps / COACH_STEP_POKE_BUCKET)
            Triple(updated, latest?.date?.takeIf { existingToday == null && it != today }, crossed)
        }
        // First reading of a new day: upload the final count of the day that just ended.
        if (finishedDay != null) enqueueDaySync(finishedDay)
        if (crossedCoachThreshold) coachTrigger.poke()
        return updated
    }

    suspend fun enqueueTodaySync() = enqueueDaySync(todayIso(), includeHealthConnect = true)

    /**
     * Marks the hardware sensor anchor stale on sign-out so steps walked while signed out are never credited
     * even when the same user signs back in on the same day.
     */
    suspend fun markReanchorOnNextReading() = readingMutex.withLock {
        anchorPrefs.edit {
            putBoolean(KEY_NEEDS_REANCHOR, true)
            remove(KEY_BOOT_EPOCH_MS)
        }
    }

    /**
     * Called when a different account signs in on this phone. The pedometer history belongs to the previous account,
     * and so does the sensor anchor: dropping both makes the next reading start the new account's day at zero, so
     * only steps taken after sign-in are counted and synced for it.
     */
    suspend fun resetForNewAccount() = readingMutex.withLock {
        dao.deleteAll()
        anchorPrefs.edit { clear() }
    }

    /** Queues the day's total; a newer total for the same day replaces any still-pending one. */
    private suspend fun enqueueDaySync(date: String, includeHealthConnect: Boolean = false) {
        val entity = dao.getDay(date)
        val hcSnapshot = if (includeHealthConnect) {
            healthConnectStore.todayStepsSnapshot(tokenStore.current()?.userId, date)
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
            ?: System.currentTimeMillis()
        val prefix = "steps-$date"
        outboxRepository.enqueue(
            type = OUTBOX_TYPE_METRIC_INGEST,
            payload = MetricIngestPayload(
                externalIdPrefix = prefix,
                metricType = "steps",
                value = mergedSteps.toDouble(),
                unit = "steps",
                recordedAtIso = Instant.ofEpochMilli(updatedAtMs).toString(),
                versionMs = updatedAtMs,
            ),
            serializer = MetricIngestPayload.serializer(),
            dedupeKey = prefix,
        )
    }

    fun schedulePeriodicSync() {
        val request = PeriodicWorkRequestBuilder<StepSyncWorker>(15, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        workManager.enqueueUniquePeriodicWork(
            StepSyncWorker.UNIQUE_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request,
        )
    }

    fun cancelPeriodicSync() {
        workManager.cancelUniqueWork(StepSyncWorker.UNIQUE_NAME)
    }

    private fun todayIso(): String = LocalDate.now().toString()

    private companion object {
        const val ANCHOR_PREFS_NAME = "healthos_step_anchor"
        const val KEY_BOOT_EPOCH_MS = "boot_epoch_ms"
        const val KEY_NEEDS_REANCHOR = "needs_reanchor"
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
