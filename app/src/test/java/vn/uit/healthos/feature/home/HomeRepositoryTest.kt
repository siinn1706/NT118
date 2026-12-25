package vn.uit.healthos.feature.home

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import vn.uit.healthos.core.network.ApiResult
import vn.uit.healthos.core.network.DataEnvelope
import vn.uit.healthos.feature.hydration.DailyHydrationTotal
import vn.uit.healthos.feature.hydration.HydrationDao
import vn.uit.healthos.feature.hydration.HydrationLogEntity
import vn.uit.healthos.feature.hydration.HydrationRepository
import vn.uit.healthos.feature.steps.MetricIngestPayload
import vn.uit.healthos.feature.steps.OUTBOX_TYPE_METRIC_INGEST
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList

class HomeRepositoryTest {

    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false; coerceInputValues = true }
    private lateinit var server: MockWebServer
    private lateinit var retrofitApi: DashboardApi

    @Before
    fun setUp() {
        server = MockWebServer().also { it.start() }
        retrofitApi = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(DashboardApi::class.java)
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private class FakeDashboardCacheDao : DashboardCacheDao {
        private val flow = MutableStateFlow<DashboardCacheEntity?>(null)
        override fun observe(): Flow<DashboardCacheEntity?> = flow.asStateFlow()
        override suspend fun get(): DashboardCacheEntity? = flow.value
        override suspend fun upsert(entity: DashboardCacheEntity) {
            flow.value = entity
        }

        override suspend fun clear() {
            flow.value = null
        }
    }

    private class FakeHydrationDao(initial: List<HydrationLogEntity> = emptyList()) : HydrationDao {
        private val entries = MutableStateFlow(initial)

        override fun observeTotalForDate(date: String): Flow<Int> =
            entries.map { list -> list.filter { it.date == date }.sumOf { it.amountMl } }

        override suspend fun totalForDate(date: String): Int =
            entries.value.filter { it.date == date }.sumOf { it.amountMl }

        override suspend fun dailyTotalsInRange(fromDate: String, toDate: String): List<DailyHydrationTotal> =
            entries.value
                .filter { it.date in fromDate..toDate }
                .groupBy { it.date }
                .map { (date, list) -> DailyHydrationTotal(date, list.sumOf { it.amountMl }) }
                .sortedByDescending { it.date }

        override fun observeLastLoggedAtForDate(date: String): Flow<Long?> =
            entries.map { list -> list.filter { it.date == date }.maxOfOrNull { it.loggedAtMs } }

        override suspend fun insert(entry: HydrationLogEntity) {
            entries.value = entries.value + entry
        }

        override suspend fun lastLoggedAt(): Long? = entries.value.maxOfOrNull { it.loggedAtMs }
    }

    private fun summaryWithWater(ml: Double): DashboardSummaryDto = DashboardSummaryDto(
        goals = listOf(
            DashboardGoalDto(id = "water", key = "water", current = ml, target = 2000.0, unit = "ml"),
        ),
    )

    @Test
    fun dashboardApiDefaultSummaryIncludesSystemTimezoneQueryParam() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"data":{"user_name":"Alex","goals":[]}}"""))

        retrofitApi.getSummary()

        val recorded = server.takeRequest()
        assertEquals("/v1/dashboard/summary", recorded.requestUrl?.encodedPath)
        assertEquals(ZoneId.systemDefault().id, recorded.requestUrl?.queryParameter("tzid"))
    }

    @Test
    fun refreshSendsExplicitZoneIdOnSummaryRequestAndReconcilesBaselineWhenIdle() = runBlocking {
        val zone = ZoneId.of("Asia/Ho_Chi_Minh")
        val day = LocalDate.of(2026, 12, 18)
        val morningMs = day.atTime(6, 45).atZone(zone).toInstant().toEpochMilli()

        // refresh() sends its three requests in parallel, so answer by path rather than by arrival order.
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                if (request.requestUrl?.encodedPath == "/v1/dashboard/summary") {
                    MockResponse().setBody(
                        """{"data":{"user_name":"Alex","goals":[{"id":"w","key":"water","current":1200,"target":2000,"unit":"ml"}]}}""",
                    )
                } else {
                    MockResponse().setBody("""{"data":[]}""")
                }
        }

        val hydrationDao = FakeHydrationDao(
            listOf(HydrationLogEntity(date = day.toString(), amountMl = 500, loggedAtMs = morningMs - 60_000L)),
        )
        var baselineDate: LocalDate? = null
        var baselineValue: Int? = null
        val repo = HomeRepository(
            api = retrofitApi,
            cacheDao = FakeDashboardCacheDao(),
            hydrationDao = hydrationDao,
            hasPendingOutbox = { _, _ -> false },
            updateHydrationBaseline = { date, serverMl, localMl ->
                baselineDate = date
                baselineValue = (serverMl - localMl).coerceAtLeast(0)
            },
            json = json,
            clock = { morningMs },
            zoneProvider = { zone },
        )

        val result = repo.refresh()
        assertTrue(result is ApiResult.Success)

        val paths = listOf(server.takeRequest(), server.takeRequest(), server.takeRequest())
        val summaryRequest = paths.first { it.requestUrl?.encodedPath == "/v1/dashboard/summary" }
        assertEquals("Asia/Ho_Chi_Minh", summaryRequest.requestUrl?.queryParameter("tzid"))
        assertEquals(day, baselineDate)
        assertEquals(700, baselineValue)
    }

    private class FakeExercisesApi(private val answers: List<List<ExerciseSuggestionDto>>) : DashboardApi {
        var calls = 0
        override suspend fun getSummary(tzid: String): DataEnvelope<DashboardSummaryDto> = throw IOException("unused")
        override suspend fun getVitalsExtended(days: Int): DataEnvelope<List<ExtendedVitalPointDto>> = throw IOException("unused")
        override suspend fun getExerciseSuggestions() = DataEnvelope(answers[calls++])
    }

    private fun exercise(source: String) =
        ExerciseSuggestionDto(id = source, title = "$source title", message = "$source message", source = source)

    private suspend fun repositoryShowing(api: DashboardApi, shown: List<ExerciseSuggestionDto>): HomeRepository {
        val cache = FakeDashboardCacheDao()
        cache.upsert(
            DashboardCacheEntity(
                summaryJson = null,
                aiAdviceJson = null,
                exercisesJson = json.encodeToString(ListSerializer(ExerciseSuggestionDto.serializer()), shown),
                vitalsJson = null,
                updatedAtMs = 42L,
            ),
        )
        return HomeRepository(
            api = api,
            cacheDao = cache,
            hydrationDao = FakeHydrationDao(),
            hasPendingOutbox = { _, _ -> false },
            updateHydrationBaseline = { _, _, _ -> },
            json = json,
        )
    }

    @Test
    fun aiExercisesReplaceTheRuleBasedOnesOnceTheServerHasThem() = runTest {
        val api = FakeExercisesApi(listOf(listOf(exercise("rule")), listOf(exercise("ai"))))
        val repo = repositoryShowing(api, listOf(exercise("rule")))

        repo.awaitAiExercises()

        val cached = repo.observeCached().first()
        assertEquals(listOf("ai"), cached?.exercises?.map { it.source })
        assertEquals(42L, cached?.updatedAtMs)
        assertEquals(2, api.calls)
    }

    @Test
    fun aiExercisesAlreadyShownAreNotAskedForAgain() = runTest {
        val api = FakeExercisesApi(emptyList())

        repositoryShowing(api, listOf(exercise("ai"))).awaitAiExercises()

        assertEquals(0, api.calls)
    }

    @Test
    fun inFlightAddWaterDuringRefreshCannotShrinkServerBaselineEvenAfterOutboxFlush() = runTest {
        val zone = ZoneId.of("Asia/Ho_Chi_Minh")
        val day = LocalDate.of(2026, 12, 18)
        val nowMs = day.atTime(9, 0).atZone(zone).toInstant().toEpochMilli()

        val txMutex = Mutex()
        val hydrationDao = FakeHydrationDao(
            listOf(HydrationLogEntity(date = day.toString(), amountMl = 500, loggedAtMs = nowMs - 300_000L)),
        )
        val outboxPrefixes = CopyOnWriteArrayList<String>()
        var serverBaselineMl = 500
        var updateBaselineCalls = 0

        val hydrationRepo = HydrationRepository(
            dao = hydrationDao,
            enqueueHydration = { payload: MetricIngestPayload ->
                outboxPrefixes.add(payload.externalIdPrefix)
            },
            runInTransaction = { block -> txMutex.withLock { block() } },
            observeBaselineFor = { MutableStateFlow(serverBaselineMl) },
            onWaterAdded = { _, _ -> },
            clock = { nowMs + 1_000L },
            zoneProvider = { zone },
        )

        val summaryEntered = CompletableDeferred<Unit>()
        val releaseSummary = CompletableDeferred<Unit>()
        val api = object : DashboardApi {
            override suspend fun getSummary(tzid: String): DataEnvelope<DashboardSummaryDto> {
                summaryEntered.complete(Unit)
                releaseSummary.await()
                // Stale response computed before the in-flight +250 ml tap reached the server.
                return DataEnvelope(summaryWithWater(1_000.0))
            }

            override suspend fun getExerciseSuggestions(): DataEnvelope<List<ExerciseSuggestionDto>> =
                DataEnvelope(emptyList())

            override suspend fun getVitalsExtended(days: Int): DataEnvelope<List<ExtendedVitalPointDto>> =
                DataEnvelope(emptyList())
        }

        val homeRepo = HomeRepository(
            api = api,
            cacheDao = FakeDashboardCacheDao(),
            hydrationDao = hydrationDao,
            hasPendingOutbox = { type, token ->
                txMutex.withLock {
                    type == OUTBOX_TYPE_METRIC_INGEST && outboxPrefixes.any { it.contains(token) }
                }
            },
            updateHydrationBaseline = { _, serverMl, localMl ->
                updateBaselineCalls++
                serverBaselineMl = (serverMl - localMl).coerceAtLeast(0)
            },
            json = json,
            clock = { nowMs },
            zoneProvider = { zone },
        )

        val refreshDeferred = async { homeRepo.refresh() }
        summaryEntered.await()

        // User taps +250 ml while getSummary() is in flight, AND OutboxWorker flushes it before getSummary() returns.
        hydrationRepo.addWater(250)
        assertTrue(outboxPrefixes.any { it.startsWith("hydration-$day-") })
        outboxPrefixes.clear()

        releaseSummary.complete(Unit)
        assertTrue(refreshDeferred.await() is ApiResult.Success)

        // Baseline must NOT be overwritten using stale serverMl=1000 against new localTotal=750.
        assertEquals(0, updateBaselineCalls)
        assertEquals(500, serverBaselineMl)
        assertEquals(750, hydrationDao.totalForDate(day.toString()))
    }

    @Test
    fun addWaterInsertsHydrationRowAndOutboxAtomicallyInsideTransaction() = runTest {
        val zone = ZoneId.of("Asia/Ho_Chi_Minh")
        val day = LocalDate.of(2026, 12, 18)
        val nowMs = day.atTime(11, 0).atZone(zone).toInstant().toEpochMilli()

        var insideTransaction = false
        var sawInsertInsideTx = false
        var sawEnqueueInsideTx = false
        val events = mutableListOf<String>()

        val backingDao = FakeHydrationDao()
        val trackedDao = object : HydrationDao by backingDao {
            override suspend fun insert(entry: HydrationLogEntity) {
                sawInsertInsideTx = insideTransaction
                events += "insert:${entry.amountMl}"
                backingDao.insert(entry)
            }
        }

        val repo = HydrationRepository(
            dao = trackedDao,
            enqueueHydration = { payload ->
                sawEnqueueInsideTx = insideTransaction
                events += "enqueue:${payload.externalIdPrefix.substringBeforeLast('-')}"
            },
            runInTransaction = { block ->
                events += "tx-begin"
                insideTransaction = true
                try {
                    block()
                } finally {
                    insideTransaction = false
                    events += "tx-end"
                }
            },
            observeBaselineFor = { MutableStateFlow(0) },
            onWaterAdded = { _, _ ->
                assertFalse(insideTransaction)
                events += "after-tx"
            },
            clock = { nowMs },
            zoneProvider = { zone },
        )

        repo.addWater(250)

        assertTrue(sawInsertInsideTx)
        assertTrue(sawEnqueueInsideTx)
        assertEquals(
            listOf("tx-begin", "insert:250", "enqueue:hydration-$day", "tx-end", "after-tx"),
            events,
        )
    }

    @Test
    fun refreshSkipsBaselineUpdateWhenLocalDateRollsOverMidRequest() = runTest {
        val zone = ZoneId.of("Asia/Ho_Chi_Minh")
        val day1 = LocalDate.of(2026, 12, 17)
        val day2 = LocalDate.of(2026, 12, 18)
        var currentNowMs = day1.atTime(23, 59, 55).atZone(zone).toInstant().toEpochMilli()
        val afterMidnightMs = day2.atTime(0, 0, 5).atZone(zone).toInstant().toEpochMilli()

        var updateBaselineCalls = 0
        val api = object : DashboardApi {
            override suspend fun getSummary(tzid: String): DataEnvelope<DashboardSummaryDto> {
                currentNowMs = afterMidnightMs
                return DataEnvelope(summaryWithWater(1_800.0))
            }

            override suspend fun getExerciseSuggestions(): DataEnvelope<List<ExerciseSuggestionDto>> =
                DataEnvelope(emptyList())

            override suspend fun getVitalsExtended(days: Int): DataEnvelope<List<ExtendedVitalPointDto>> =
                DataEnvelope(emptyList())
        }

        val homeRepo = HomeRepository(
            api = api,
            cacheDao = FakeDashboardCacheDao(),
            hydrationDao = FakeHydrationDao(),
            hasPendingOutbox = { _, _ -> false },
            updateHydrationBaseline = { _, _, _ -> updateBaselineCalls++ },
            json = json,
            clock = { currentNowMs },
            zoneProvider = { zone },
        )

        assertTrue(homeRepo.refresh() is ApiResult.Success)
        assertEquals(0, updateBaselineCalls)
    }

    private fun summaryFailingApi(): DashboardApi = object : DashboardApi {
        override suspend fun getSummary(tzid: String): DataEnvelope<DashboardSummaryDto> =
            throw IOException("summary unavailable")

        override suspend fun getExerciseSuggestions(): DataEnvelope<List<ExerciseSuggestionDto>> =
            DataEnvelope(emptyList())

        override suspend fun getVitalsExtended(days: Int): DataEnvelope<List<ExtendedVitalPointDto>> =
            DataEnvelope(emptyList())
    }

    private fun cachedSummaryAt(updatedAtMs: Long) = DashboardCacheEntity(
        summaryJson = json.encodeToString(DashboardSummaryDto.serializer(), summaryWithWater(1_500.0)),
        aiAdviceJson = null,
        exercisesJson = null,
        vitalsJson = null,
        updatedAtMs = updatedAtMs,
    )

    private fun repoWith(api: DashboardApi, cacheDao: DashboardCacheDao, nowMs: Long, zone: ZoneId) = HomeRepository(
        api = api,
        cacheDao = cacheDao,
        hydrationDao = FakeHydrationDao(),
        hasPendingOutbox = { _, _ -> false },
        updateHydrationBaseline = { _, _, _ -> },
        json = json,
        clock = { nowMs },
        zoneProvider = { zone },
    )

    @Test
    fun partialRefreshOnANewDayDropsYesterdaysSummaryInsteadOfRestampingIt() = runTest {
        val zone = ZoneId.of("Asia/Ho_Chi_Minh")
        val yesterdayMs = LocalDate.of(2026, 12, 17).atTime(21, 0).atZone(zone).toInstant().toEpochMilli()
        val todayMs = LocalDate.of(2026, 12, 18).atTime(7, 0).atZone(zone).toInstant().toEpochMilli()
        val cacheDao = FakeDashboardCacheDao().apply { upsert(cachedSummaryAt(yesterdayMs)) }

        assertTrue(repoWith(summaryFailingApi(), cacheDao, todayMs, zone).refresh() is ApiResult.Success)

        val stored = cacheDao.get()!!
        assertNull(stored.summaryJson)
        assertEquals(todayMs, stored.updatedAtMs)
        assertEquals("[]", stored.vitalsJson)
    }

    @Test
    fun partialRefreshOnTheSameDayKeepsTodaysCachedSummary() = runTest {
        val zone = ZoneId.of("Asia/Ho_Chi_Minh")
        val earlierMs = LocalDate.of(2026, 12, 18).atTime(6, 0).atZone(zone).toInstant().toEpochMilli()
        val laterMs = LocalDate.of(2026, 12, 18).atTime(9, 0).atZone(zone).toInstant().toEpochMilli()
        val cacheDao = FakeDashboardCacheDao().apply { upsert(cachedSummaryAt(earlierMs)) }

        assertTrue(repoWith(summaryFailingApi(), cacheDao, laterMs, zone).refresh() is ApiResult.Success)

        val stored = cacheDao.get()!!
        assertNotNull(stored.summaryJson)
        assertEquals(cachedSummaryAt(earlierMs).summaryJson, stored.summaryJson)
    }
}
