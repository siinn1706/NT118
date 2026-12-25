package vn.uit.healthos.feature.meds

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import vn.uit.healthos.core.data.db.SnapshotCacheDao
import vn.uit.healthos.core.data.db.SnapshotCacheEntity
import vn.uit.healthos.core.data.outbox.OutboxDao
import vn.uit.healthos.core.data.outbox.OutboxEntity
import vn.uit.healthos.core.data.session.SessionTokens
import vn.uit.healthos.core.data.session.TokenStore
import vn.uit.healthos.core.network.ApiResult
import vn.uit.healthos.feature.widget.WidgetKind
import java.time.Instant

class DoseActionOutboxTest {

    private lateinit var server: MockWebServer
    private lateinit var api: MedsApi
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        api = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(MedsApi::class.java)
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun mapsAllThreeNotificationActionsToOutboxSpecs() {
        val done = mapDoseAction(DoseActionReceiver.ACTION_DONE, "rem-1", "occ-1")
        val skip = mapDoseAction(DoseActionReceiver.ACTION_SKIP, "rem-1", "occ-1")
        val snooze = mapDoseAction(DoseActionReceiver.ACTION_SNOOZE, "rem-1", "occ-1", snoozeMinutes = 10)

        assertNotNull(done)
        assertEquals(OUTBOX_TYPE_DOSE_DONE, done?.outboxType)
        assertEquals("done", done?.cacheStatus)

        assertEquals(OUTBOX_TYPE_DOSE_SKIP, skip?.outboxType)
        assertEquals("skipped", skip?.cacheStatus)

        assertEquals(OUTBOX_TYPE_DOSE_SNOOZE, snooze?.outboxType)
        assertEquals("snoozed", snooze?.cacheStatus)
        assertEquals(10, snooze?.payload?.snoozeMinutes)
    }

    @Test
    fun doseDoneAndSnoozeHandlersCallMatchingReminderEndpoints() = runTest {
        val occJson = """{"data":{"id":"occ-1","reminder_id":"rem-1","title":"Med","type":"medicine","scheduled_at":"2026-11-23T08:00:00Z","status":"done"}}"""
        server.enqueue(MockResponse().setResponseCode(200).setBody(occJson))
        server.enqueue(MockResponse().setResponseCode(200).setBody(occJson))

        val payload = json.encodeToString(
            DoseActionOutboxPayload.serializer(),
            DoseActionOutboxPayload("rem-1", "occ-1", snoozeMinutes = 10),
        )

        val doneRes = DoseDoneOutboxHandler(api, json).send(payload)
        assertTrue(doneRes is ApiResult.Success)
        val req1 = server.takeRequest()
        assertEquals("/v1/reminders/rem-1/done", req1.path)
        assertTrue(req1.body.readUtf8().contains("occ-1"))

        val snoozeRes = DoseSnoozeOutboxHandler(api, json).send(payload)
        assertTrue(snoozeRes is ApiResult.Success)
        val req2 = server.takeRequest()
        assertEquals("/v1/reminders/rem-1/snooze", req2.path)
        assertTrue(req2.body.readUtf8().contains("\"minutes\":10"))

        // Offline snooze with absolute snoozeUntilMs sends ISO `until` and omits `minutes`.
        server.enqueue(MockResponse().setResponseCode(200).setBody(occJson))
        val untilMs = 1_765_000_000_000L
        val absolutePayload = json.encodeToString(
            DoseActionOutboxPayload.serializer(),
            DoseActionOutboxPayload("rem-1", "occ-1", snoozeMinutes = 10, snoozeUntilMs = untilMs),
        )
        val absRes = DoseSnoozeOutboxHandler(api, json).send(absolutePayload)
        assertTrue(absRes is ApiResult.Success)
        val req3 = server.takeRequest()
        val req3Body = req3.body.readUtf8()
        assertTrue(req3Body.contains("\"until\":\"2025-12-06T05:46:40Z\""))
        org.junit.Assert.assertFalse(req3Body.contains("\"minutes\""))
    }

    @Test
    fun doseActionDedupeKeyScopesToOccurrenceId() {
        assertEquals("dose.action:occ-123", doseActionDedupeKey("occ-123"))
        assertEquals("dose.action:occ-456", doseActionDedupeKey("occ-456"))
    }

    @Test
    fun medicationPlanCreateBodyAlwaysSerializesExplicitDynamicTzid() {
        val body = MedicationPlanCreateBody(
            name = "Vitamin D",
            tzid = "America/New_York",
            doseTimes = listOf("08:00"),
        )
        val encoded = json.encodeToString(MedicationPlanCreateBody.serializer(), body)
        assertTrue(encoded.contains("\"tzid\":\"America/New_York\""))
    }

    @Test
    fun refreshAndRescheduleSkipsWorkAndNetworkWhenSignedOut() = runTest {
        val tokenStore = FakeTokenStore(null)
        val dao = FakeDoseCacheDao()
        var scheduledAlarms = 0
        var scheduledPeriodic = 0
        var widgetUpdates = 0

        val repo = createRepository(
            tokenStore = tokenStore,
            doseCacheDao = dao,
            onScheduleAlarms = { _, _ -> scheduledAlarms++ },
            onSchedulePeriodic = { scheduledPeriodic++ },
            onUpdateWidgets = { widgetUpdates++ },
        )

        val result = repo.refreshAndReschedule()

        assertTrue(result is ApiResult.Failure)
        assertEquals(0, server.requestCount)
        assertEquals(0, scheduledAlarms)
        assertEquals(0, scheduledPeriodic)
        assertEquals(0, widgetUpdates)
    }

    @Test
    fun refreshAndRescheduleDoesNotRearmAlarmsAfterSessionExpiresOn401() = runTest {
        val tokenStore = FakeTokenStore(SessionTokens("acc-a", "ref-a", "user-a"))
        val existingDose = DoseCacheEntity(
            occurrenceId = "occ-existing",
            reminderId = "rem-1",
            planId = "plan-1",
            planName = "Metformin",
            strength = "500 mg",
            scheduledAtMs = System.currentTimeMillis() + 3_600_000L,
            status = "pending",
        )
        val dao = FakeDoseCacheDao(listOf(existingDose))
        val stoppedAlarms = mutableListOf<String>()
        var scheduledAlarms = 0
        var scheduledPeriodic = 0
        var cancelledPeriodic = 0
        var widgetUpdates = 0

        lateinit var repo: MedsRepository
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                // Simulate 401 refresh failure clearing the session and cancelling active alarms mid-flight.
                runBlocking {
                    tokenStore.clear()
                    repo.stopAllAlarmsAndNotifications()
                }
                return MockResponse().setResponseCode(401)
                    .setBody("""{"error":{"code":"UNAUTHORIZED","message":"expired"}}""")
            }
        }

        repo = createRepository(
            tokenStore = tokenStore,
            doseCacheDao = dao,
            onScheduleAlarms = { _, _ -> scheduledAlarms++ },
            onStopAlarm = { stoppedAlarms += it },
            onSchedulePeriodic = { scheduledPeriodic++ },
            onCancelPeriodic = { cancelledPeriodic++ },
            onUpdateWidgets = { widgetUpdates++ },
        )

        val result = repo.refreshAndReschedule()

        assertTrue(result is ApiResult.Failure)
        assertEquals(listOf("occ-existing"), stoppedAlarms)
        assertEquals(0, scheduledAlarms)
        assertEquals(0, scheduledPeriodic)
        assertEquals(1, cancelledPeriodic)
        assertEquals(0, widgetUpdates)
    }

    @Test
    fun refreshAndRescheduleDiscardsStaleAccountDataAfterAccountSwitch() = runTest {
        val tokenStore = FakeTokenStore(SessionTokens("acc-a", "ref-a", "user-a"))
        val dao = FakeDoseCacheDao()
        val futureIso = Instant.ofEpochMilli(System.currentTimeMillis() + 7_200_000L).toString()
        var scheduledAlarms = 0
        var scheduledPeriodic = 0
        var widgetUpdates = 0

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                // Simulate User B signing in while User A's dose refresh is in flight.
                runBlocking {
                    tokenStore.save(SessionTokens("acc-b", "ref-b", "user-b"))
                }
                return when {
                    request.path?.startsWith("/v1/medications/today") == true -> MockResponse()
                        .setResponseCode(200)
                        .setBody(
                            """{"data":[{"occurrence_id":"occ-user-a","reminder_id":"rem-a","medication_plan_id":"plan-a","plan_name":"User A Med","strength":"10 mg","scheduled_at":"$futureIso","status":"pending"}]}""",
                        )
                    else -> MockResponse().setResponseCode(200).setBody("""{"data":[]}""")
                }
            }
        }

        val repo = createRepository(
            tokenStore = tokenStore,
            doseCacheDao = dao,
            onScheduleAlarms = { _, _ -> scheduledAlarms++ },
            onSchedulePeriodic = { scheduledPeriodic++ },
            onUpdateWidgets = { widgetUpdates++ },
        )

        val result = repo.refreshAndReschedule()

        assertTrue(result is ApiResult.Failure)
        assertTrue(dao.getAll().isEmpty())
        assertEquals(0, scheduledAlarms)
        assertEquals(0, scheduledPeriodic)
        assertEquals(0, widgetUpdates)
    }

    @Test
    fun refreshAndRescheduleWritesDosesAndArmsAlarmsForActiveAccount() = runTest {
        val tokenStore = FakeTokenStore(SessionTokens("acc-a", "ref-a", "user-a"))
        val dao = FakeDoseCacheDao()
        val futureIso = Instant.ofEpochMilli(System.currentTimeMillis() + 7_200_000L).toString()
        val armed = mutableListOf<String>()
        var scheduledPeriodic = 0
        var widgetUpdates = 0

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path?.startsWith("/v1/medications/today") == true -> MockResponse()
                    .setResponseCode(200)
                    .setBody(
                        """{"data":[{"occurrence_id":"occ-a1","reminder_id":"rem-a1","medication_plan_id":"plan-a1","plan_name":"Amlodipine","strength":"5 mg","scheduled_at":"$futureIso","status":"pending"}]}""",
                    )
                else -> MockResponse()
                    .setResponseCode(200)
                    .setBody(
                        """{"data":[{"id":"occ-a1","reminder_id":"rem-a1","title":"Amlodipine","type":"medicine","scheduled_at":"$futureIso","status":"pending"}]}""",
                    )
            }
        }

        val repo = createRepository(
            tokenStore = tokenStore,
            doseCacheDao = dao,
            onScheduleAlarms = { doses, _ -> armed += doses.map { it.occurrenceId } },
            onSchedulePeriodic = { scheduledPeriodic++ },
            onUpdateWidgets = { widgetUpdates++ },
        )

        val result = repo.refreshAndReschedule()

        assertTrue(result is ApiResult.Success)
        assertEquals(listOf("occ-a1"), dao.getAll().map { it.occurrenceId })
        assertEquals(listOf("occ-a1"), armed)
        assertEquals(1, scheduledPeriodic)
        assertEquals(1, widgetUpdates)
        assertFalse(dao.getAll().isEmpty())
    }

    @Test
    fun everyKnownReminderTypeIsCachedWithItsTypeAndArmed() = runTest {
        val dao = FakeDoseCacheDao()
        val futureIso = Instant.ofEpochMilli(System.currentTimeMillis() + 7_200_000L).toString()
        val armed = mutableListOf<String>()
        fun occurrence(type: String) =
            """{"id":"occ-$type","reminder_id":"rem-$type","title":"$type","type":"$type","scheduled_at":"$futureIso","status":"pending"}"""
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = MockResponse().setResponseCode(200).setBody(
                if (request.path?.startsWith("/v1/reminders/occurrences") == true) {
                    """{"data":[${listOf("medicine", "exercise", "appointment", "future-type").joinToString { occurrence(it) }}]}"""
                } else {
                    """{"data":[]}"""
                },
            )
        }

        createRepository(
            tokenStore = FakeTokenStore(SessionTokens("acc-a", "ref-a", "user-a")),
            doseCacheDao = dao,
            onScheduleAlarms = { doses, _ -> armed += doses.map { it.occurrenceId } },
        ).refreshAndReschedule()

        assertEquals(listOf("occ-medicine", "occ-exercise", "occ-appointment"), armed)
        assertEquals(listOf("medicine", "exercise", "appointment"), dao.getAll().map { it.type })
    }

    @Test
    fun remindersWithoutAPlanAreListedAndDeletingOneStopsItsAlarm() = runTest {
        val futureIso = Instant.ofEpochMilli(System.currentTimeMillis() + 7_200_000L).toString()
        val dao = FakeDoseCacheDao(
            listOf("walk", "checkup").map { id ->
                DoseCacheEntity("occ-$id", "rem-$id", "", id, null, System.currentTimeMillis() + 7_200_000L, "pending", type = "exercise")
            },
        )
        val stopped = mutableListOf<String>()
        var deleteStatus = 500
        fun reminder(id: String, extra: String = "") =
            """{"id":"rem-$id","type":"exercise","title":"$id","time":"18:00","repeat":"daily","done":false$extra}"""
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    request.method == "DELETE" -> MockResponse().setResponseCode(deleteStatus)
                    path == "/v1/reminders" -> MockResponse().setBody(
                        """{"data":[${reminder("walk")},${reminder("checkup")},""" +
                            """${reminder("dose", ""","medication_plan_id":"plan-1"""")},""" +
                            """{"id":"rem-past","type":"appointment","title":"past","time":"08:00","repeat":"once","done":false}]}""",
                    )
                    path.startsWith("/v1/reminders/occurrences") -> MockResponse().setBody(
                        """{"data":[{"id":"occ-checkup","reminder_id":"rem-checkup","title":"checkup","type":"exercise",""" +
                            """"scheduled_at":"$futureIso","status":"pending"}]}""",
                    )
                    else -> MockResponse().setBody("""{"data":[]}""")
                }
            }
        }
        val repo = createRepository(
            tokenStore = FakeTokenStore(SessionTokens("acc-a", "ref-a", "user-a")),
            doseCacheDao = dao,
            onStopAlarm = { stopped += it },
        )
        suspend fun listed() = repo.cachedPlans.first()?.value?.reminders.orEmpty().map { it.id }

        repo.refreshPlans()
        assertEquals(listOf("rem-walk", "rem-checkup"), listed())

        assertTrue(repo.deleteReminder("rem-checkup") is ApiResult.Failure)
        assertEquals(listOf("rem-walk", "rem-checkup"), listed())
        assertFalse("occ-checkup" in stopped)

        // Already gone on the server: the alarm must still go quiet here.
        deleteStatus = 404
        assertTrue(repo.deleteReminder("rem-checkup") is ApiResult.Success)
        assertEquals(listOf("rem-walk"), listed())
        assertTrue("occ-checkup" in stopped)
    }

    private fun createRepository(
        tokenStore: TokenStore,
        doseCacheDao: DoseCacheDao,
        onScheduleAlarms: (List<DoseCacheEntity>, Long) -> Unit = { _, _ -> },
        onStopAlarm: (String) -> Unit = {},
        onSchedulePeriodic: () -> Unit = {},
        onCancelPeriodic: () -> Unit = {},
        onUpdateWidgets: (List<WidgetKind>) -> Unit = {},
    ): MedsRepository = MedsRepository(
        api = api,
        doseCacheDao = doseCacheDao,
        outboxDao = FakeOutboxDao(),
        tokenStore = tokenStore,
        snapshotCacheDao = FakeSnapshotCacheDao(),
        json = json,
        scheduleAllAlarms = onScheduleAlarms,
        scheduleSnoozeAlarm = { _, _ -> 0L },
        cancelAlarm = {},
        stopAlarm = onStopAlarm,
        dismissNotification = {},
        dismissAllNotifications = {},
        enqueueDoseAction = { _, _, _ -> },
        schedulePeriodicReschedule = onSchedulePeriodic,
        cancelPeriodicReschedule = onCancelPeriodic,
        updateWidgets = onUpdateWidgets,
    )

    private class FakeTokenStore(initial: SessionTokens?) : TokenStore {
        private val state = MutableStateFlow(initial)
        override val tokens: Flow<SessionTokens?> = state
        override fun current(): SessionTokens? = state.value
        override suspend fun save(tokens: SessionTokens) {
            state.value = tokens
        }
        override suspend fun clear() {
            state.value = null
        }
        override suspend fun replaceIfCurrent(expectedRefreshToken: String, next: SessionTokens): Boolean = false
        override suspend fun clearIfCurrent(expectedRefreshToken: String?): Boolean = false
    }

    private class FakeDoseCacheDao(initial: List<DoseCacheEntity> = emptyList()) : DoseCacheDao {
        private val items = LinkedHashMap<String, DoseCacheEntity>().apply {
            initial.forEach { put(it.occurrenceId, it) }
        }

        override fun observeInWindow(startMs: Long, endMs: Long): Flow<List<DoseCacheEntity>> =
            flowOf(items.values.filter { it.type == "medicine" && it.scheduledAtMs in startMs until endMs })

        override suspend fun getInWindow(startMs: Long, endMs: Long): List<DoseCacheEntity> =
            items.values.filter { it.scheduledAtMs in startMs until endMs }

        override suspend fun upcomingPending(fromMs: Long): List<DoseCacheEntity> =
            items.values.filter {
                (it.status == "pending" || it.status == "snoozed") &&
                    (it.snoozedUntilMs ?: it.scheduledAtMs) >= fromMs
            }

        override suspend fun getForPlan(planId: String, reminderIds: List<String>): List<DoseCacheEntity> =
            items.values.filter { it.planId == planId || it.reminderId in reminderIds }

        override suspend fun getForReminder(reminderId: String): List<DoseCacheEntity> =
            items.values.filter { it.reminderId == reminderId }

        override suspend fun deleteByIds(occurrenceIds: List<String>) {
            occurrenceIds.forEach { items.remove(it) }
        }

        override suspend fun getById(occurrenceId: String): DoseCacheEntity? = items[occurrenceId]

        override suspend fun getAll(): List<DoseCacheEntity> = items.values.toList()

        override suspend fun upsertAll(items: List<DoseCacheEntity>) {
            items.forEach { this.items[it.occurrenceId] = it }
        }

        override suspend fun updateStatus(occurrenceId: String, status: String, snoozedUntilMs: Long?) {
            items[occurrenceId]?.let {
                items[occurrenceId] = it.copy(status = status, snoozedUntilMs = snoozedUntilMs)
            }
        }

        override suspend fun pruneOlderThan(olderThanMs: Long) {
            items.entries.removeIf { it.value.scheduledAtMs < olderThanMs }
        }

        override suspend fun clearAll() {
            items.clear()
        }
    }

    private class FakeOutboxDao : OutboxDao {
        override suspend fun insert(entity: OutboxEntity): Long = 1L
        override suspend fun pending(afterId: Long, limit: Int): List<OutboxEntity> = emptyList()
        override suspend fun pendingOfType(type: String, afterId: Long, limit: Int): List<OutboxEntity> = emptyList()
        override suspend fun delete(id: Long) = Unit
        override suspend fun markFailed(id: Long, error: String) = Unit
        override suspend fun markHeld(id: Long, error: String) = Unit
        override suspend fun deleteByDedupeKey(key: String) = Unit
        override suspend fun deleteByTypeAndEvent(type: String, dedupeKey: String, clientEventToken: String): Int = 0
        override suspend fun hasDedupeKey(key: String): Boolean = false
        override suspend fun hasPendingWithToken(type: String, token: String): Boolean = false
        override fun observeCount(): Flow<Int> = flowOf(0)
        override fun observeCountByType(type: String): Flow<Int> = flowOf(0)
    }

    private class FakeSnapshotCacheDao : SnapshotCacheDao {
        private val map = LinkedHashMap<String, SnapshotCacheEntity>()
        override suspend fun get(key: String): SnapshotCacheEntity? = map[key]
        override suspend fun put(entity: SnapshotCacheEntity) {
            map[entity.cacheKey] = entity
        }
        override suspend fun delete(key: String) {
            map.remove(key)
        }
    }
}
