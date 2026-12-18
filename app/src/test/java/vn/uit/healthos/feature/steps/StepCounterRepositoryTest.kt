package vn.uit.healthos.feature.steps

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import vn.uit.healthos.feature.healthconnect.HcTodaySteps
import vn.uit.healthos.feature.healthconnect.HealthConnectStoredState
import vn.uit.healthos.feature.healthconnect.selectHcTodaySteps
import java.time.LocalDate
import java.time.ZoneId

class StepCounterRepositoryTest {

    private val zone = ZoneId.of("Asia/Ho_Chi_Minh")

    private class FakeDailyStepDao(initial: List<DailyStepEntity> = emptyList()) : DailyStepDao {
        private val rows = MutableStateFlow(initial.associateBy { it.date })

        override fun observeDay(date: String): Flow<DailyStepEntity?> = rows.map { it[date] }

        override suspend fun getDay(date: String): DailyStepEntity? = rows.value[date]

        override fun observeRecent(limit: Int): Flow<List<DailyStepEntity>> =
            rows.map { map -> map.values.sortedByDescending { it.date }.take(limit) }

        override suspend fun upsert(entity: DailyStepEntity) {
            rows.value = rows.value + (entity.date to entity)
        }

        override suspend fun deleteAll() {
            rows.value = emptyMap()
        }
    }

    private class FakeAnchorStore(
        private var storedBootCount: Long? = null,
        private var reanchor: Boolean = false,
    ) : StepAnchorStore {
        override fun bootCount(): Long? = storedBootCount
        override fun needsReanchor(): Boolean = reanchor
        override fun saveAnchor(bootCount: Long?) {
            storedBootCount = bootCount?.takeIf { it >= 0L }
            reanchor = false
        }

        override fun markNeedsReanchor() {
            storedBootCount = null
            reanchor = true
        }

        override fun clear() {
            storedBootCount = null
            reanchor = false
        }
    }

    @Test
    fun midnightRolloverPreservesYesterdaysHigherHealthConnectStepCount() = runTest {
        val yesterday = LocalDate.of(2026, 12, 17)
        val today = LocalDate.of(2026, 12, 18)
        val hcSyncAtMs = yesterday.atTime(23, 0).atZone(zone).toInstant().toEpochMilli()
        val lastSensorAtMs = yesterday.atTime(23, 55).atZone(zone).toInstant().toEpochMilli()
        val afterMidnightMs = today.atTime(0, 2).atZone(zone).toInstant().toEpochMilli()

        val dao = FakeDailyStepDao(
            listOf(
                DailyStepEntity(
                    date = yesterday.toString(),
                    steps = 3_500,
                    lastSensorValue = 23_500L,
                    updatedAtMs = lastSensorAtMs,
                ),
            ),
        )
        val storedHc = HealthConnectStoredState(
            linkedUserId = "user-a",
            linkedAtMs = yesterday.atStartOfDay(zone).toInstant().toEpochMilli(),
            hcTodayStepsDate = yesterday.toString(),
            hcTodaySteps = 8_200,
            hcTodayStepsUpdatedAtMs = hcSyncAtMs,
        )
        val enqueued = mutableListOf<Pair<MetricIngestPayload, String>>()

        val repo = StepCounterRepository(
            dao = dao,
            anchorStore = FakeAnchorStore(storedBootCount = 12L),
            enqueueMetric = { payload, dedupeKey -> enqueued += payload to dedupeKey },
            hcStepsSnapshot = { userId, dateIso -> selectHcTodaySteps(storedHc, userId, dateIso) },
            observeHcSteps = { userId, dateIso -> MutableStateFlow(selectHcTodaySteps(storedHc, userId, dateIso)) },
            currentUserId = { "user-a" },
            observeUserId = { MutableStateFlow("user-a") },
            onCoachPoke = {},
            schedulePeriodicWork = {},
            cancelPeriodicWork = {},
            bootCountProvider = { 12L },
            clock = { afterMidnightMs },
            zoneProvider = { zone },
        )

        val rolled = repo.onSensorCounterReading(rawCounterValue = 23_540L, nowMs = afterMidnightMs)

        assertEquals(today.toString(), rolled.date)
        assertEquals(40, rolled.steps)

        assertEquals(1, enqueued.size)
        val (payload, dedupeKey) = enqueued.single()
        assertEquals("steps-$yesterday", dedupeKey)
        assertEquals("steps-$yesterday", payload.externalIdPrefix)
        assertEquals(8_200.0, payload.value, 0.0)
        assertEquals(lastSensorAtMs, payload.versionMs)
    }

    @Test
    fun midnightRolloverDoesNotLeakTodayOrOtherUserHealthConnectStepsIntoYesterday() = runTest {
        val yesterday = LocalDate.of(2026, 12, 17)
        val today = LocalDate.of(2026, 12, 18)
        val lastSensorAtMs = yesterday.atTime(23, 55).atZone(zone).toInstant().toEpochMilli()
        val afterMidnightMs = today.atTime(0, 2).atZone(zone).toInstant().toEpochMilli()

        val dao = FakeDailyStepDao(
            listOf(
                DailyStepEntity(
                    date = yesterday.toString(),
                    steps = 3_500,
                    lastSensorValue = 23_500L,
                    updatedAtMs = lastSensorAtMs,
                ),
            ),
        )
        // Cached HC steps already belong to today, not yesterday.
        val storedHcToday = HealthConnectStoredState(
            linkedUserId = "user-a",
            linkedAtMs = yesterday.atStartOfDay(zone).toInstant().toEpochMilli(),
            hcTodayStepsDate = today.toString(),
            hcTodaySteps = 9_900,
            hcTodayStepsUpdatedAtMs = afterMidnightMs,
        )
        val enqueued = mutableListOf<MetricIngestPayload>()

        val repo = StepCounterRepository(
            dao = dao,
            anchorStore = FakeAnchorStore(storedBootCount = 12L),
            enqueueMetric = { payload, _ -> enqueued += payload },
            hcStepsSnapshot = { userId, dateIso -> selectHcTodaySteps(storedHcToday, userId, dateIso) },
            observeHcSteps = { _, _ -> MutableStateFlow(HcTodaySteps()) },
            currentUserId = { "user-a" },
            observeUserId = { MutableStateFlow("user-a") },
            onCoachPoke = {},
            schedulePeriodicWork = {},
            cancelPeriodicWork = {},
            bootCountProvider = { 12L },
            clock = { afterMidnightMs },
            zoneProvider = { zone },
        )

        repo.onSensorCounterReading(rawCounterValue = 23_520L, nowMs = afterMidnightMs)

        assertEquals(1, enqueued.size)
        assertEquals("steps-$yesterday", enqueued.single().externalIdPrefix)
        assertEquals(3_500.0, enqueued.single().value, 0.0)
    }

    @Test
    fun repositoryIgnoresWallClockJumpsWhenBootCountIsUnchangedAndDetectsRealReboot() = runTest {
        val day = LocalDate.of(2026, 12, 18)
        val t0645 = day.atTime(6, 45).atZone(zone).toInstant().toEpochMilli()
        val t1400 = day.atTime(14, 0).atZone(zone).toInstant().toEpochMilli()
        val t2220 = day.atTime(22, 20).atZone(zone).toInstant().toEpochMilli()
        val t2230 = day.atTime(22, 30).atZone(zone).toInstant().toEpochMilli()

        var bootCount = 19L
        val dao = FakeDailyStepDao()
        val repo = StepCounterRepository(
            dao = dao,
            anchorStore = FakeAnchorStore(),
            enqueueMetric = { _, _ -> },
            hcStepsSnapshot = { _, _ -> HcTodaySteps() },
            observeHcSteps = { _, _ -> MutableStateFlow(HcTodaySteps()) },
            currentUserId = { "user-a" },
            observeUserId = { MutableStateFlow("user-a") },
            onCoachPoke = {},
            schedulePeriodicWork = {},
            cancelPeriodicWork = {},
            bootCountProvider = { bootCount },
            clock = { t0645 },
            zoneProvider = { zone },
        )

        assertEquals(0, repo.onSensorCounterReading(40_000L, nowMs = t0645).steps)
        assertEquals(300, repo.onSensorCounterReading(40_300L, nowMs = t1400).steps)
        assertEquals(550, repo.onSensorCounterReading(40_550L, nowMs = t2220).steps)

        // Device reboots (bootCount increments 19 -> 20): new raw counter is steps taken since reboot.
        bootCount = 20L
        assertEquals(700, repo.onSensorCounterReading(150L, nowMs = t2230).steps)
    }
}
