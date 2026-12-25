package vn.uit.healthos.feature.meds

import androidx.work.WorkManager
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import vn.uit.healthos.core.data.db.Snapshot
import vn.uit.healthos.core.data.db.SnapshotCacheDao
import vn.uit.healthos.core.data.db.SnapshotStore
import vn.uit.healthos.core.data.outbox.OutboxDao
import vn.uit.healthos.core.data.outbox.OutboxRepository
import vn.uit.healthos.core.data.session.TokenStore
import vn.uit.healthos.core.data.session.UserDataCleanup
import vn.uit.healthos.core.network.ApiError
import vn.uit.healthos.core.network.ApiResult
import vn.uit.healthos.core.network.apiCall
import vn.uit.healthos.core.time.localDayTicker
import vn.uit.healthos.feature.widget.NextDoseSelector
import vn.uit.healthos.feature.widget.WidgetKind
import vn.uit.healthos.feature.widget.WidgetUpdater
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [known] percents updated with the [fetched] ones: a plan whose adherence failed to load (null) keeps its value, and a
 * plan with no dose due yet has none, since the server's 0% would read as "every dose missed".
 */
internal fun mergeAdherence(known: Map<String, Int>, fetched: List<Pair<String, AdherenceDto?>>): Map<String, Int> {
    val loaded = fetched.mapNotNull { (id, adherence) -> adherence?.let { id to it } }
    return known - loaded.map { it.first }.toSet() +
        loaded.mapNotNull { (id, adherence) -> adherence.percentIfDue?.let { id to it } }
}

/** The medication plans and their adherence as the server last returned them. */
@Serializable
data class MedsPlansCache(
    val plans: List<MedicationPlanDto>,
    /** Adherence percent over the last month, by plan id. */
    val adherence: Map<String, Int> = emptyMap(),
    /** Reminders that belong to no plan, such as those made from an AI chat answer. */
    val reminders: List<ReminderDto> = emptyList(),
)

@Singleton
class MedsRepository internal constructor(
    private val api: MedsApi,
    private val doseCacheDao: DoseCacheDao,
    private val outboxDao: OutboxDao,
    private val tokenStore: TokenStore,
    snapshotCacheDao: SnapshotCacheDao,
    private val json: Json,
    private val scheduleAllAlarms: (List<DoseCacheEntity>, Long) -> Unit,
    private val scheduleSnoozeAlarm: (DoseCacheEntity, Int) -> Long,
    private val cancelAlarm: (String) -> Unit,
    private val stopAlarm: (String) -> Unit,
    private val dismissNotification: (String) -> Unit,
    private val dismissAllNotifications: () -> Unit,
    private val enqueueDoseAction: suspend (String, DoseActionOutboxPayload, String) -> Unit,
    private val schedulePeriodicReschedule: () -> Unit,
    private val cancelPeriodicReschedule: () -> Unit,
    private val updateWidgets: suspend (List<WidgetKind>) -> Unit,
) {
    @Inject
    constructor(
        api: MedsApi,
        doseCacheDao: DoseCacheDao,
        alarmScheduler: DoseAlarmScheduler,
        outboxRepository: OutboxRepository,
        outboxDao: OutboxDao,
        workManager: WorkManager,
        widgetUpdater: WidgetUpdater,
        tokenStore: TokenStore,
        snapshotCacheDao: SnapshotCacheDao,
        json: Json,
    ) : this(
        api = api,
        doseCacheDao = doseCacheDao,
        outboxDao = outboxDao,
        tokenStore = tokenStore,
        snapshotCacheDao = snapshotCacheDao,
        json = json,
        scheduleAllAlarms = alarmScheduler::scheduleAll,
        scheduleSnoozeAlarm = { dose, minutes -> alarmScheduler.scheduleSnooze(dose, minutes = minutes) },
        cancelAlarm = alarmScheduler::cancel,
        stopAlarm = alarmScheduler::stop,
        dismissNotification = alarmScheduler::dismissNotification,
        dismissAllNotifications = alarmScheduler::dismissAllNotifications,
        enqueueDoseAction = { type, payload, dedupeKey ->
            outboxRepository.enqueue(
                type = type,
                payload = payload,
                serializer = DoseActionOutboxPayload.serializer(),
                dedupeKey = dedupeKey,
            )
        },
        schedulePeriodicReschedule = { RescheduleWorker.schedulePeriodic(workManager) },
        cancelPeriodicReschedule = { RescheduleWorker.cancelPeriodic(workManager) },
        updateWidgets = { kinds -> widgetUpdater.update(kinds) },
    )
    private val zone: ZoneId get() = ZoneId.systemDefault()

    private val plansStore = SnapshotStore(snapshotCacheDao, json, PLANS_CACHE_KEY, MedsPlansCache.serializer())

    /** The cached plan list, at once from memory or disk. */
    val cachedPlans: Flow<Snapshot<MedsPlansCache>?> get() = plansStore.snapshots

    /** Serializes cache writes so a refresh never overwrites a dose action recorded while it was in flight. */
    private val cacheMutex = Mutex()

    /** Today's doses; switches to the new day's window at local midnight. */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeTodayDoses(): Flow<List<DoseCacheEntity>> =
        localDayTicker().flatMapLatest { day ->
            doseCacheDao.observeInWindow(startOfDayMs(day), startOfDayMs(day.plusDays(1)))
        }

    /**
     * Doses across the same lookback/lookahead window as [vn.uit.healthos.feature.widget.NextDoseWidget],
     * so Home and home-screen widgets always agree on late snoozed doses and tomorrow's first dose.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeNextDoseWindow(): Flow<List<DoseCacheEntity>> =
        localDayTicker().flatMapLatest { day ->
            doseCacheDao.observeInWindow(
                startMs = startOfDayMs(day) - NextDoseSelector.LOOKBACK_MS,
                endMs = startOfDayMs(day.plusDays(1)) + NextDoseSelector.LOOKAHEAD_MS,
            )
        }

    suspend fun listPlans(): ApiResult<List<MedicationPlanDto>> =
        apiCall(json) { api.listPlans().data }

    /**
     * Refreshes today's doses (and their alarms), the plan list, each plan's adherence and the reminders without a
     * plan. All but the doses land in the plan cache; an adherence or reminder list that fails to load keeps its last
     * known value.
     */
    suspend fun refreshPlans(): ApiResult<Unit> = coroutineScope {
        val ownerId = tokenStore.current()?.userId
            ?: return@coroutineScope ApiResult.Failure(ApiError(UNAUTHENTICATED_CODE, "Not signed in", 401))
        val doses = async { refreshAndReschedule() }
        val reminders = async { (apiCall(json) { api.listReminders().data } as? ApiResult.Success)?.data }
        val result = when (val plansRes = listPlans()) {
            is ApiResult.Success -> {
                val plans = plansRes.data.filter { it.status != "cancelled" }
                val fetched = plans.take(ADHERENCE_PLAN_LIMIT)
                    .map { plan -> async { plan.id to (getAdherence(plan.id) as? ApiResult.Success)?.data } }
                    .awaitAll()
                val standalone = reminders.await()?.filter { it.isStandalone }
                if (tokenStore.current()?.userId == ownerId) {
                    val ids = plans.mapTo(HashSet()) { it.id }
                    val cached = plansStore.current()?.value
                    val known = cached?.adherence.orEmpty().filterKeys { it in ids }
                    plansStore.put(
                        MedsPlansCache(
                            plans = plans,
                            adherence = mergeAdherence(known, fetched),
                            reminders = standalone ?: cached?.reminders.orEmpty(),
                        ),
                    )
                }
                ApiResult.Success(Unit)
            }
            is ApiResult.Failure -> plansRes
        }
        doses.await()
        result
    }

    /** Forgets the cached plans; the next visit loads the signed-in account's own. */
    suspend fun clearPlansCache() = plansStore.clear()

    /**
     * Cancels every scheduled dose alarm currently cached in Room, cancels [RescheduleWorker],
     * and dismisses any active notifications on [DoseAlarmReceiver.CHANNEL_ID].
     * Must run before `userDataDao.clearAll()` wipes `dose_cache`.
     */
    suspend fun stopAllAlarmsAndNotifications() {
        cacheMutex.withLock {
            doseCacheDao.getAll().forEach { dose ->
                stopAlarm(dose.occurrenceId)
            }
            cancelPeriodicReschedule()
        }
        dismissAllNotifications()
    }

    suspend fun getPlanDetail(planId: String): ApiResult<MedicationPlanDetailDto> =
        apiCall(json) { api.getPlanDetail(planId).data }

    suspend fun getAdherence(planId: String, period: AdherencePeriod = AdherencePeriod.MONTH): ApiResult<AdherenceDto> =
        apiCall(json) { api.getAdherence(planId, period.apiValue).data }

    suspend fun createPlan(body: MedicationPlanCreateBody): ApiResult<MedicationPlanDetailDto> {
        val res = apiCall(json) { api.createPlan(body).data }
        if (res is ApiResult.Success) {
            plansStore.invalidate()
            refreshAndReschedule()
        }
        return res
    }

    /**
     * Edits a plan. When the body carries new dose times the server replaces the plan's reminders, so the alarms of
     * the old ones ([reminderIds]) are stopped before the new schedule is fetched.
     */
    suspend fun updatePlan(
        planId: String,
        reminderIds: Collection<String>,
        body: MedicationPlanUpdateBody,
    ): ApiResult<MedicationPlanDto> {
        val res = apiCall(json) { api.updatePlan(planId, body).data }
        if (res is ApiResult.Success) {
            plansStore.edit { cache -> cache.withPlan(res.data) }
            if (body.doseTimes != null) stopPlanDoses(planId, reminderIds)
            refreshAndReschedule()
        }
        return res
    }

    /** [reminderIds] are the plan's child reminders, used to stop cached doses that carry no plan id. */
    suspend fun pausePlan(
        planId: String,
        reminderIds: Collection<String>,
        reason: String? = null,
    ): ApiResult<MedicationPlanDto> {
        val res = apiCall(json) { api.pausePlan(planId, MedicationPauseBody(reason)).data }
        if (res is ApiResult.Success) {
            plansStore.edit { cache -> cache.withPlan(res.data) }
            stopPlanDoses(planId, reminderIds)
            refreshAndReschedule()
        }
        return res
    }

    suspend fun resumePlan(planId: String): ApiResult<MedicationPlanDto> {
        val res = apiCall(json) { api.resumePlan(planId).data }
        if (res is ApiResult.Success) {
            plansStore.edit { cache -> cache.withPlan(res.data) }
            refreshAndReschedule()
        }
        return res
    }

    suspend fun refillPlan(planId: String, supplyUnits: Int): ApiResult<MedicationPlanDto> {
        val res = apiCall(json) { api.refillPlan(planId, MedicationRefillBody(supplyUnits)).data }
        if (res is ApiResult.Success) plansStore.edit { cache -> cache.withPlan(res.data) }
        return res
    }

    suspend fun deletePlan(planId: String, reminderIds: Collection<String>): ApiResult<Unit> {
        val res = apiCall(json) { api.deletePlan(planId) }
        if (res is ApiResult.Success) {
            plansStore.edit { cache -> cache.copy(plans = cache.plans.filterNot { it.id == planId }) }
            stopPlanDoses(planId, reminderIds)
            refreshAndReschedule()
        }
        return res
    }

    /** A reminder was created outside this tab: arms its alarm and makes the next visit list it. */
    suspend fun onReminderCreated() {
        plansStore.invalidate()
        refreshAndReschedule()
    }

    /** Deletes a reminder that belongs to no plan. One the server no longer has counts as deleted. */
    suspend fun deleteReminder(reminderId: String): ApiResult<Unit> {
        val res = apiCall(json) { api.deleteReminder(reminderId) }
        if (res is ApiResult.Failure && res.error.httpStatus != 404) return res
        plansStore.edit { cache -> cache.copy(reminders = cache.reminders.filterNot { it.id == reminderId }) }
        stopOpenDoses { doseCacheDao.getForReminder(reminderId) }
        refreshAndReschedule()
        return ApiResult.Success(Unit)
    }

    /**
     * Updates Room immediately so offline actions reflect in the UI at once, cancels/snoozes the local alarm,
     * and enqueues the backend sync in the outbox. Doses that are no longer open (taken, skipped, cancelled…) are
     * left untouched so repeated taps or stale notifications cannot send duplicate actions.
     */
    suspend fun recordDoseAction(dose: DoseCacheEntity, action: String) =
        recordDoseActionById(dose.occurrenceId, action)

    /**
     * Records an action against an existing cached occurrence only; stale or unauthenticated
     * notification broadcasts whose occurrence is no longer in `dose_cache` are ignored.
     */
    suspend fun recordDoseActionById(occurrenceId: String, action: String) {
        val recorded = cacheMutex.withLock { recordDoseActionLocked(occurrenceId, action) }
        if (recorded) updateWidgets(listOf(WidgetKind.NEXT_DOSE, WidgetKind.SMART_COACH))
    }

    /** Returns true when the action was recorded. */
    private suspend fun recordDoseActionLocked(occurrenceId: String, action: String): Boolean {
        dismissNotification(occurrenceId)
        val current = doseCacheDao.getById(occurrenceId) ?: return false
        if (!DoseStatus.of(current.status).isOpen) return false
        val spec = mapDoseAction(action, current.reminderId, current.occurrenceId) ?: return false
        val snoozeUntil = if (action == DoseActionReceiver.ACTION_SNOOZE) {
            scheduleSnoozeAlarm(current, spec.payload.snoozeMinutes)
        } else {
            cancelAlarm(current.occurrenceId)
            null
        }
        doseCacheDao.upsertAll(listOf(current.copy(status = spec.cacheStatus, snoozedUntilMs = snoozeUntil)))
        val outboxPayload = if (snoozeUntil != null) {
            spec.payload.copy(snoozeUntilMs = snoozeUntil)
        } else {
            spec.payload
        }
        enqueueDoseAction(
            spec.outboxType,
            outboxPayload,
            doseActionDedupeKey(current.occurrenceId),
        )
        return true
    }

    /**
     * Refreshes today + the next 48 h of occurrences into Room, drops doses the server no longer has, stops alarms
     * for doses that are no longer open, and re-arms exact alarms for the rest.
     */
    suspend fun refreshAndReschedule(): ApiResult<Unit> {
        val ownerId = tokenStore.current()?.userId
            ?: return ApiResult.Failure(ApiError(UNAUTHENTICATED_CODE, "Not signed in", 401))
        val nowMs = System.currentTimeMillis()
        val currentZone = zone
        val tzid = currentZone.id
        val fromMs = minOf(LocalDate.now(currentZone).atStartOfDay(currentZone).toInstant().toEpochMilli(), nowMs - LOOKBACK_MS)
        val toMs = nowMs + LOOKAHEAD_MS

        val todayRes = apiCall(json) { api.getTodayDoses(tzid).data }
        val occRes = if (tokenStore.current()?.userId == ownerId) {
            apiCall(json) {
                api.listOccurrences(
                    Instant.ofEpochMilli(fromMs).toString(),
                    Instant.ofEpochMilli(toMs).toString(),
                    tzid,
                ).data
            }
        } else {
            ApiResult.Failure(ApiError(UNAUTHENTICATED_CODE, "Session changed", 401))
        }

        // Network calls stay outside the lock so an offline refresh never delays a dose action.
        val reconciled = cacheMutex.withLock {
            reconcile(ownerId, todayRes, occRes, fromMs, toMs, nowMs)
        }
        if (reconciled) {
            updateWidgets(listOf(WidgetKind.NEXT_DOSE, WidgetKind.SMART_COACH))
        }
        return when {
            !reconciled -> ApiResult.Failure(ApiError(UNAUTHENTICATED_CODE, "Session changed", 401))
            todayRes is ApiResult.Failure -> todayRes
            else -> ApiResult.Success(Unit)
        }
    }

    private suspend fun reconcile(
        ownerId: String,
        todayRes: ApiResult<List<MedicationDoseDto>>,
        occRes: ApiResult<List<ReminderOccurrenceDto>>,
        fromMs: Long,
        toMs: Long,
        nowMs: Long,
    ): Boolean {
        if (tokenStore.current()?.userId != ownerId) return false

        if (todayRes is ApiResult.Success || occRes is ApiResult.Success) {
            val fetched = LinkedHashMap<String, DoseCacheEntity>()
            (occRes as? ApiResult.Success)?.data?.forEach { occ ->
                val type = ReminderType.of(occ.type) ?: return@forEach
                val ms = parseIsoMillis(occ.scheduledAt) ?: return@forEach
                fetched[occ.id] = DoseCacheEntity(
                    occurrenceId = occ.id,
                    reminderId = occ.reminderId,
                    planId = occ.medicationPlanId.orEmpty(),
                    planName = occ.title,
                    strength = occ.strength,
                    scheduledAtMs = ms,
                    status = occ.status,
                    snoozedUntilMs = occ.snoozedUntil?.let(::parseIsoMillis),
                    type = type.wire,
                )
            }
            (todayRes as? ApiResult.Success)?.data?.forEach { dose ->
                val ms = parseIsoMillis(dose.scheduledAt) ?: return@forEach
                fetched[dose.occurrenceId] = DoseCacheEntity(
                    occurrenceId = dose.occurrenceId,
                    reminderId = dose.reminderId,
                    planId = dose.medicationPlanId,
                    planName = dose.planName,
                    strength = dose.strength,
                    scheduledAtMs = ms,
                    status = dose.status,
                    snoozedUntilMs = fetched[dose.occurrenceId]?.snoozedUntilMs,
                )
            }

            val diff = diffDoseCache(
                cached = doseCacheDao.getInWindow(fromMs, toMs),
                fetched = fetched,
                authoritative = occRes is ApiResult.Success,
                queuedActionIds = queuedDoseActionIds(),
            )
            if (tokenStore.current()?.userId != ownerId) return false
            if (diff.deleteIds.isNotEmpty()) doseCacheDao.deleteByIds(diff.deleteIds)
            if (diff.upserts.isNotEmpty()) doseCacheDao.upsertAll(diff.upserts)
            diff.cancelAlarmIds.forEach(stopAlarm)
        }

        if (tokenStore.current()?.userId != ownerId) return false
        doseCacheDao.pruneOlderThan(nowMs - PRUNE_AGE_MS)
        scheduleAllAlarms(doseCacheDao.upcomingPending(nowMs), nowMs)
        schedulePeriodicReschedule()
        return true
    }

    /** Stops every open cached dose of a plan right away, so a paused/deleted plan goes quiet even offline. */
    private suspend fun stopPlanDoses(planId: String, reminderIds: Collection<String>) =
        stopOpenDoses { doseCacheDao.getForPlan(planId, reminderIds.toList()) }

    private suspend fun stopOpenDoses(select: suspend () -> List<DoseCacheEntity>) {
        cacheMutex.withLock {
            select()
                .filter { DoseStatus.of(it.status).isOpen }
                .forEach { dose ->
                    stopAlarm(dose.occurrenceId)
                    doseCacheDao.updateStatus(dose.occurrenceId, DoseStatus.CANCELLED.wire, null)
                }
        }
        updateWidgets(listOf(WidgetKind.NEXT_DOSE, WidgetKind.SMART_COACH))
    }

    private suspend fun queuedDoseActionIds(): Set<String> {
        val ids = HashSet<String>()
        var cursor = 0L
        while (true) {
            val batch = outboxDao.pending(afterId = cursor, limit = OUTBOX_PAGE_SIZE)
            if (batch.isEmpty()) break
            batch.forEach { item ->
                if (item.type in DOSE_OUTBOX_TYPES) {
                    decodeDosePayload(json, item.payloadJson)?.let { ids += it.occurrenceId }
                }
            }
            cursor = batch.last().id
        }
        return ids
    }

    private fun startOfDayMs(day: LocalDate): Long = day.atStartOfDay(zone).toInstant().toEpochMilli()

    private fun MedsPlansCache.withPlan(plan: MedicationPlanDto): MedsPlansCache =
        copy(plans = plans.map { if (it.id == plan.id) plan else it })

    private companion object {
        const val UNAUTHENTICATED_CODE = "UNAUTHENTICATED"
        const val PLANS_CACHE_KEY = "meds_plans"
        const val ADHERENCE_PLAN_LIMIT = 10
        const val LOOKBACK_MS = 12 * 3600_000L
        const val LOOKAHEAD_MS = 48 * 3600_000L
        const val PRUNE_AGE_MS = 48 * 3600_000L
        const val OUTBOX_PAGE_SIZE = 200
    }
}

@Module
@InstallIn(SingletonComponent::class)
object MedsCacheModule {
    @Provides
    @IntoSet
    fun provideMedsCacheCleanup(repository: MedsRepository): UserDataCleanup =
        object : UserDataCleanup {
            override suspend fun clear() {
                repository.stopAllAlarmsAndNotifications()
                repository.clearPlansCache()
            }

            override suspend fun onSessionEnded() {
                repository.stopAllAlarmsAndNotifications()
            }
        }
}

internal fun doseActionDedupeKey(occurrenceId: String): String = "dose.action:$occurrenceId"
