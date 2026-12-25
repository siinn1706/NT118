package vn.uit.healthos.core.data.outbox

import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkQuery
import androidx.work.workDataOf
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import vn.uit.healthos.core.data.session.AppPreferencesRepository
import vn.uit.healthos.core.data.session.TokenStore
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class OutboxRepository @Inject constructor(
    private val dao: OutboxDao,
    private val workManager: WorkManager,
    private val json: Json,
    private val tokenStore: TokenStore,
    private val preferences: AppPreferencesRepository,
) {
    val pendingCount: Flow<Int> = dao.observeCount()

    fun pendingCount(type: String): Flow<Int> = dao.observeCountByType(type)

    /**
     * Queues [payload] for the signed-in account (or, with no session, the last account whose data is on the phone;
     * see [OutboxRetention.ownerOf]); with a [dedupeKey], older pending items carrying the same key are dropped first.
     */
    suspend fun <T> enqueue(type: String, payload: T, serializer: KSerializer<T>, dedupeKey: String? = null) {
        if (dedupeKey != null) dao.deleteByDedupeKey(dedupeKey)
        dao.insert(
            OutboxEntity(
                type = type,
                payloadJson = json.encodeToString(serializer, payload),
                createdAt = System.currentTimeMillis(),
                dedupeKey = dedupeKey,
                ownerUserId = OutboxRetention.ownerOf(tokenStore.current()?.userId, preferences.localDataOwner()),
            ),
        )
        scheduleSync()
    }

    /** Whether an item queued with [dedupeKey] is still waiting to be sent. */
    suspend fun isQueued(dedupeKey: String): Boolean = dao.hasDedupeKey(dedupeKey)

    /** Whether any pending outbox item of [type] carries [payloadToken] (e.g. a date-scoped hydration prefix). */
    suspend fun hasPending(type: String, payloadToken: String): Boolean = dao.hasPendingWithToken(type, payloadToken)

    suspend fun deleteSosEmailForEvent(eventId: String) {
        dao.deleteByTypeAndEvent(
            type = "sos.email",
            dedupeKey = "sos.email:$eventId",
            clientEventToken = "\"client_event_id\":\"$eventId\"",
        )
    }

    /**
     * Builds before the capped retry scheduled the outbox under [OutboxWorker.LEGACY_UNIQUE_NAME] with WorkManager's
     * exponential backoff, which can hold the head of that chain for hours with every later run blocked behind it.
     * Cancelling the chain drops those queued runs (not outbox items), and pruning clears them from WorkManager's DB.
     *
     * Only the head is cancelled, which cancels everything chained behind it in one pass. `cancelUniqueWork` would walk
     * the rest of the chain again for every run in it, and on a phone with thousands of queued runs that one
     * transaction keeps WorkManager's database busy long enough to stall every other sync.
     */
    suspend fun retireLegacyWork() {
        val chainHead = WorkQuery.Builder.fromUniqueWorkNames(listOf(OutboxWorker.LEGACY_UNIQUE_NAME))
            .addStates(listOf(WorkInfo.State.ENQUEUED, WorkInfo.State.RUNNING))
            .build()
        workManager.getWorkInfosFlow(chainHead).first().forEach { workManager.cancelWorkById(it.id) }
        workManager.pruneWork()
    }

    fun cancelSync() {
        workManager.cancelUniqueWork(OutboxWorker.UNIQUE_NAME)
        workManager.cancelUniqueWork(OutboxWorker.RETRY_NAME)
    }

    /**
     * Runs the outbox as soon as the device is online; chains after a run already in progress. A pending delayed retry
     * is dropped because this run covers it, so new items and app starts never wait behind an old backoff.
     */
    fun scheduleSync() {
        workManager.cancelUniqueWork(OutboxWorker.RETRY_NAME)
        workManager.enqueueUniqueWork(OutboxWorker.UNIQUE_NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, request(attempt = 0))
    }

    /** Runs the outbox again after a capped backoff (see [OutboxBackoff]) once a run left retryable items. */
    fun scheduleRetry(attempt: Int) {
        workManager.enqueueUniqueWork(
            OutboxWorker.RETRY_NAME,
            ExistingWorkPolicy.REPLACE,
            request(attempt, delayMs = OutboxBackoff.delayMs(attempt)),
        )
    }

    private fun request(attempt: Int, delayMs: Long = 0) = OneTimeWorkRequestBuilder<OutboxWorker>()
        .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
        .setInputData(workDataOf(OutboxWorker.KEY_ATTEMPT to attempt))
        .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
        .build()
}
