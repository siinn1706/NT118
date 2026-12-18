package vn.uit.healthos.feature.hydration

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import vn.uit.healthos.core.data.db.AppDatabase
import vn.uit.healthos.core.data.outbox.OutboxRepository
import vn.uit.healthos.core.time.localDayTicker
import vn.uit.healthos.feature.coach.CoachTrigger
import vn.uit.healthos.feature.healthconnect.HealthConnectHub
import vn.uit.healthos.feature.steps.MetricIngestPayload
import vn.uit.healthos.feature.steps.OUTBOX_TYPE_METRIC_INGEST
import vn.uit.healthos.feature.widget.ServerHydrationBaselineStore
import vn.uit.healthos.feature.widget.WidgetKind
import vn.uit.healthos.feature.widget.WidgetUpdater
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Entity(tableName = "hydration_logs")
data class HydrationLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val date: String,
    val amountMl: Int,
    val loggedAtMs: Long,
)

/** Combined local + server-baseline hydration view for today, preserving whether any drink was logged on this phone. */
data class TodayHydrationState(
    val localTotalMl: Int,
    val serverBaselineMl: Int,
    val lastLocalDrinkTodayMs: Long?,
) {
    val totalMl: Int get() = (serverBaselineMl + localTotalMl).coerceAtLeast(0)
}

data class DailyHydrationTotal(
    val date: String,
    val totalMl: Int,
)

@Dao
interface HydrationDao {
    @Query("SELECT COALESCE(SUM(amountMl), 0) FROM hydration_logs WHERE date = :date")
    fun observeTotalForDate(date: String): Flow<Int>

    @Query("SELECT COALESCE(SUM(amountMl), 0) FROM hydration_logs WHERE date = :date")
    suspend fun totalForDate(date: String): Int

    @Query(
        "SELECT date, COALESCE(SUM(amountMl), 0) AS totalMl FROM hydration_logs " +
            "WHERE date >= :fromDate AND date <= :toDate GROUP BY date ORDER BY date DESC",
    )
    suspend fun dailyTotalsInRange(fromDate: String, toDate: String): List<DailyHydrationTotal>

    @Query("SELECT MAX(loggedAtMs) FROM hydration_logs WHERE date = :date")
    fun observeLastLoggedAtForDate(date: String): Flow<Long?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entry: HydrationLogEntity)

    /** Time of the latest log of any day, so a waking day that crosses midnight still measures the gap right. */
    @Query("SELECT MAX(loggedAtMs) FROM hydration_logs")
    suspend fun lastLoggedAt(): Long?
}

@Singleton
class HydrationRepository internal constructor(
    private val dao: HydrationDao,
    private val enqueueHydration: suspend (MetricIngestPayload) -> Unit,
    private val runInTransaction: suspend (suspend () -> Unit) -> Unit,
    private val observeBaselineFor: (LocalDate) -> Flow<Int>,
    private val onWaterAdded: suspend (amountMl: Int, loggedAtMs: Long) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zoneProvider: () -> ZoneId = ZoneId::systemDefault,
) {
    @Inject
    constructor(
        database: AppDatabase,
        dao: HydrationDao,
        outboxRepository: OutboxRepository,
        baselineStore: ServerHydrationBaselineStore,
        widgetUpdater: WidgetUpdater,
        coachTrigger: CoachTrigger,
        healthConnectHub: HealthConnectHub,
    ) : this(
        dao = dao,
        enqueueHydration = { payload ->
            outboxRepository.enqueue(
                type = OUTBOX_TYPE_METRIC_INGEST,
                payload = payload,
                serializer = MetricIngestPayload.serializer(),
            )
        },
        runInTransaction = { block -> database.withTransaction { block() } },
        observeBaselineFor = baselineStore::observeBaselineFor,
        onWaterAdded = { amountMl, now ->
            widgetUpdater.update(WidgetKind.HYDRATION_DEPENDENT)
            coachTrigger.poke()
            // Best-effort non-blocking write-back to Health Connect when the active account opted in.
            runCatching { healthConnectHub.writeHydration(amountMl, now) }
                .onFailure { if (it is CancellationException) throw it }
        },
    )

    /** Today's hydration state (local rows + server baseline); switches at local midnight. */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeTodayHydrationState(): Flow<TodayHydrationState> =
        localDayTicker().flatMapLatest { day ->
            val dateKey = day.toString()
            combine(
                dao.observeTotalForDate(dateKey),
                observeBaselineFor(day),
                dao.observeLastLoggedAtForDate(dateKey),
            ) { localTotal, serverBaseline, lastLocalToday ->
                TodayHydrationState(
                    localTotalMl = localTotal,
                    serverBaselineMl = serverBaseline,
                    lastLocalDrinkTodayMs = lastLocalToday,
                )
            }
        }.distinctUntilChanged()

    /** Today's displayed total (`serverBaselineMl + localTotal`); switches to the new day's total at local midnight. */
    fun observeTodayMl(): Flow<Int> =
        observeTodayHydrationState().map { it.totalMl }.distinctUntilChanged()

    suspend fun lastLoggedAtMs(): Long? = dao.lastLoggedAt()

    suspend fun addWater(amountMl: Int = 250) {
        val now = clock()
        val today = Instant.ofEpochMilli(now).atZone(zoneProvider()).toLocalDate().toString()
        val payload = MetricIngestPayload(
            externalIdPrefix = "hydration-$today-${UUID.randomUUID().toString().take(8)}",
            metricType = "hydration_ml",
            value = amountMl.toDouble(),
            unit = "ml",
            recordedAtIso = Instant.ofEpochMilli(now).toString(),
            versionMs = now,
        )
        runInTransaction {
            dao.insert(HydrationLogEntity(date = today, amountMl = amountMl, loggedAtMs = now))
            enqueueHydration(payload)
        }
        onWaterAdded(amountMl, now)
    }
}
