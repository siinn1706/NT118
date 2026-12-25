package vn.uit.healthos.feature.home

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import vn.uit.healthos.core.data.outbox.OutboxRepository
import vn.uit.healthos.core.network.ApiResult
import vn.uit.healthos.core.network.apiCall
import vn.uit.healthos.feature.hydration.HydrationDao
import vn.uit.healthos.feature.steps.OUTBOX_TYPE_METRIC_INGEST
import vn.uit.healthos.feature.widget.ServerHydrationBaselineStore
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** The AI usually needs 3 to 20 seconds for its exercise suggestions. */
private val AI_EXERCISE_WAITS = listOf(8.seconds, 20.seconds)
private val exerciseListSerializer = ListSerializer(ExerciseSuggestionDto.serializer())

data class CachedDashboard(
    val summary: DashboardSummaryDto?,
    val exercises: List<ExerciseSuggestionDto>,
    val vitals: List<ExtendedVitalPointDto>,
    val updatedAtMs: Long,
)

@Singleton
class HomeRepository internal constructor(
    private val api: DashboardApi,
    private val cacheDao: DashboardCacheDao,
    private val hydrationDao: HydrationDao,
    private val hasPendingOutbox: suspend (type: String, token: String) -> Boolean,
    private val updateHydrationBaseline: suspend (date: LocalDate, serverMl: Int, localTotalMl: Int) -> Unit,
    private val json: Json,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zoneProvider: () -> ZoneId = ZoneId::systemDefault,
) {
    @Inject
    constructor(
        api: DashboardApi,
        cacheDao: DashboardCacheDao,
        hydrationDao: HydrationDao,
        outboxRepository: OutboxRepository,
        hydrationBaselineStore: ServerHydrationBaselineStore,
        json: Json,
    ) : this(
        api = api,
        cacheDao = cacheDao,
        hydrationDao = hydrationDao,
        hasPendingOutbox = outboxRepository::hasPending,
        updateHydrationBaseline = hydrationBaselineStore::updateBaseline,
        json = json,
    )
    fun observeCached(): Flow<CachedDashboard?> = cacheDao.observe().map { entity ->
        entity?.let {
            CachedDashboard(
                summary = it.summaryJson?.let { raw ->
                    runCatching { json.decodeFromString(DashboardSummaryDto.serializer(), raw) }.getOrNull()
                },
                exercises = it.exercisesJson?.let { raw ->
                    runCatching {
                        json.decodeFromString(ListSerializer(ExerciseSuggestionDto.serializer()), raw)
                    }.getOrNull()
                }.orEmpty(),
                vitals = it.vitalsJson?.let { raw ->
                    runCatching {
                        json.decodeFromString(ListSerializer(ExtendedVitalPointDto.serializer()), raw)
                    }.getOrNull()
                }.orEmpty(),
                updatedAtMs = it.updatedAtMs,
            )
        }
    }.flowOn(Dispatchers.Default)

    /**
     * The server answers with rule-based suggestions while the AI is still writing. Asks again after each of [waits]
     * and shows the AI suggestions as soon as they exist.
     */
    suspend fun awaitAiExercises(waits: List<Duration> = AI_EXERCISE_WAITS) {
        for (wait in waits) {
            val shown = cacheDao.get()?.exercisesJson?.let { raw ->
                runCatching { json.decodeFromString(exerciseListSerializer, raw) }.getOrNull()
            }
            if (shown.isNullOrEmpty() || shown.any { it.source == DashboardCopy.SOURCE_AI }) return
            delay(wait)
            val latest = (apiCall(json) { api.getExerciseSuggestions().data } as? ApiResult.Success)?.data ?: continue
            if (latest.none { it.source == DashboardCopy.SOURCE_AI }) continue
            cacheDao.get()?.let { cached ->
                cacheDao.upsert(cached.copy(exercisesJson = json.encodeToString(exerciseListSerializer, latest)))
            }
            return
        }
    }

    suspend fun refresh(): ApiResult<Unit> = coroutineScope {
        val zone = zoneProvider()
        val today = Instant.ofEpochMilli(clock()).atZone(zone).toLocalDate()
        val todayStr = today.toString()
        val hydrationOutboxToken = "hydration-$todayStr-"
        val localTotalBefore = hydrationDao.totalForDate(todayStr)
        val hadPendingBefore = hasPendingOutbox(OUTBOX_TYPE_METRIC_INGEST, hydrationOutboxToken)

        val summaryDef = async { apiCall(json) { api.getSummary(tzid = zone.id).data } }
        val exercisesDef = async { apiCall(json) { api.getExerciseSuggestions().data } }
        val vitalsDef = async { apiCall(json) { api.getVitalsExtended(days = 7).data } }

        val summaryRes = summaryDef.await()
        val exercisesRes = exercisesDef.await()
        val vitalsRes = vitalsDef.await()

        val currentTodayStr = Instant.ofEpochMilli(clock()).atZone(zoneProvider()).toLocalDate().toString()
        if (summaryRes is ApiResult.Success && currentTodayStr == todayStr) {
            val serverMl = summaryRes.data.toKpis().hydrationMl
            val hadPendingAfter = hasPendingOutbox(OUTBOX_TYPE_METRIC_INGEST, hydrationOutboxToken)
            val localTotalAfter = hydrationDao.totalForDate(todayStr)
            if (
                serverMl != null &&
                !hadPendingBefore &&
                !hadPendingAfter &&
                localTotalAfter == localTotalBefore
            ) {
                updateHydrationBaseline(today, serverMl, localTotalBefore)
            }
        }

        val existing = cacheDao.get()
        val anySuccess = summaryRes is ApiResult.Success ||
            exercisesRes is ApiResult.Success ||
            vitalsRes is ApiResult.Success

        if (anySuccess) {
            // A summary describes one calendar day. When today's summary failed, yesterday's cached one must not be
            // carried forward under today's timestamp; null lets the UI show its loading/empty state instead.
            val existingSummaryIsToday = existing?.let {
                Instant.ofEpochMilli(it.updatedAtMs).atZone(zone).toLocalDate() == today
            } == true
            cacheDao.upsert(
                DashboardCacheEntity(
                    summaryJson = (summaryRes as? ApiResult.Success)?.data
                        ?.let { json.encodeToString(DashboardSummaryDto.serializer(), it) }
                        ?: existing?.summaryJson?.takeIf { existingSummaryIsToday },
                    // The coach replaced the dashboard advice on mobile; the column stays only for the stored schema.
                    aiAdviceJson = null,
                    exercisesJson = (exercisesRes as? ApiResult.Success)?.data
                        ?.let { json.encodeToString(ListSerializer(ExerciseSuggestionDto.serializer()), it) }
                        ?: existing?.exercisesJson,
                    vitalsJson = (vitalsRes as? ApiResult.Success)?.data
                        ?.let { json.encodeToString(ListSerializer(ExtendedVitalPointDto.serializer()), it) }
                        ?: existing?.vitalsJson,
                    updatedAtMs = clock(),
                ),
            )
            ApiResult.Success(Unit)
        } else {
            val failure = (summaryRes as? ApiResult.Failure)
                ?: (exercisesRes as? ApiResult.Failure)
                ?: (vitalsRes as ApiResult.Failure)
            failure
        }
    }
}
