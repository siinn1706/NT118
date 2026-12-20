package vn.uit.healthos.feature.healthconnect

import androidx.health.connect.client.HealthConnectClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.uit.healthos.core.network.ApiError
import vn.uit.healthos.core.network.ApiResult
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneId

class HealthConnectHubTest {

    private val zone = ZoneId.of("Asia/Ho_Chi_Minh")
    private val linkedAtMs = LocalDate.of(2026, 12, 18).atTime(6, 0).atZone(zone).toInstant().toEpochMilli()
    private val syncTimeMs = LocalDate.of(2026, 12, 18).atTime(10, 0).atZone(zone).toInstant().toEpochMilli()

    private class FakeStore(initial: HealthConnectStoredState = HealthConnectStoredState()) :
        HealthConnectStoreGateway {
        private val flow = MutableStateFlow(initial)
        override val state: Flow<HealthConnectStoredState> = flow.asStateFlow()

        var updateTodayStepsCalls = 0
        var updateHrCursorCalls = 0
        var updateLastSyncAtCalls = 0
        var updateLastSyncedScopesCalls = 0
        var clearCalls = 0

        override suspend fun current(): HealthConnectStoredState = flow.value

        override suspend fun setLinked(userId: String, linkedAtMs: Long) {
            val cur = flow.value
            if (cur.linkedUserId == userId && cur.linkedAtMs != null) return
            flow.value = HealthConnectStoredState(linkedUserId = userId, linkedAtMs = linkedAtMs)
        }

        override suspend fun updateTodaySteps(dateIso: String, steps: Int, updatedAtMs: Long) {
            updateTodayStepsCalls++
            flow.value = flow.value.copy(
                hcTodayStepsDate = dateIso,
                hcTodaySteps = steps.coerceIn(0, HealthConnectMerger.MAX_DAILY_STEPS),
                hcTodayStepsUpdatedAtMs = updatedAtMs,
            )
        }

        override suspend fun updateHrCursor(lastSyncedHrInstantMs: Long, changesToken: String?) {
            updateHrCursorCalls++
            flow.value = flow.value.copy(
                lastSyncedHrInstantMs = lastSyncedHrInstantMs,
                hrChangesToken = changesToken?.takeIf { it.isNotBlank() },
            )
        }

        override suspend fun updateLastSyncAt(nowMs: Long) {
            updateLastSyncAtCalls++
            flow.value = flow.value.copy(lastSyncAtMs = nowMs)
        }

        override suspend fun updateLastSyncedScopes(scopesCsv: String) {
            updateLastSyncedScopesCalls++
            flow.value = flow.value.copy(lastSyncedScopesCsv = scopesCsv)
        }

        override suspend fun clear() {
            clearCalls++
            flow.value = HealthConnectStoredState()
        }
    }

    private class FakePlatform(
        var permissions: Set<String> = setOf(HealthConnectHub.READ_STEPS, HealthConnectHub.READ_HEART_RATE),
        var onAggregateSteps: suspend (Long, Long) -> Int = { _, _ -> 0 },
        var onFetchHeartRate: suspend (HealthConnectStoredState, Long, Long) -> HcHeartRateFetchResult = { _, _, _ ->
            HcHeartRateFetchResult(emptyList(), "tok-next")
        },
    ) : HealthConnectPlatformGateway {
        override val ownPackageName: String = "vn.uit.healthos"
        override fun sdkStatus(): Int = HealthConnectClient.SDK_AVAILABLE
        override suspend fun readGrantedPermissionsStrict(): Set<String> = permissions
        override suspend fun aggregateSteps(startMs: Long, endMs: Long): Int = onAggregateSteps(startMs, endMs)
        override suspend fun fetchNewHeartRateSamples(
            stored: HealthConnectStoredState,
            linkedAtMs: Long,
            nowMs: Long,
        ): HcHeartRateFetchResult = onFetchHeartRate(stored, linkedAtMs, nowMs)

        override suspend fun insertHeartRate(bpm: Long, measuredAtMs: Long) = Unit
        override suspend fun insertHydration(amountMl: Int, loggedAtMs: Long) = Unit
    }

    private class FakeBackend(
        initialUserId: String? = "user-a",
        var cachedDevice: String? = "dev-1",
        var onSyncPermissions: suspend (List<String>) -> ApiResult<Unit> = { ApiResult.Success(Unit) },
        var onUploadHeartRateBatch: suspend (List<PreparedHeartRateRecord>) -> ApiResult<Unit> = {
            ApiResult.Success(Unit)
        },
    ) : HealthConnectSyncBackend {
        val userFlow = MutableStateFlow(initialUserId)
        override val currentUserIdFlow: Flow<String?> = userFlow.asStateFlow()
        var enqueueTodaySyncCalls = 0
        var notifyStepsChangedCalls = 0
        val uploadedChunks = mutableListOf<List<PreparedHeartRateRecord>>()

        override suspend fun currentUserId(): String? = userFlow.value
        override suspend fun cachedDeviceId(): String? = cachedDevice
        override suspend fun syncPermissions(scopes: List<String>): ApiResult<Unit> = onSyncPermissions(scopes)
        override suspend fun uploadHeartRateBatch(chunk: List<PreparedHeartRateRecord>): ApiResult<Unit> {
            uploadedChunks += chunk
            return onUploadHeartRateBatch(chunk)
        }

        override suspend fun enqueueTodayStepsSync() {
            enqueueTodaySyncCalls++
        }

        override suspend fun notifyStepsChanged() {
            notifyStepsChangedCalls++
        }
    }

    private fun makeSamples(count: Int, startMs: Long): List<HcHeartRateInput> =
        (0 until count).map { index ->
            val ts = startMs + index * 1_000L
            HcHeartRateInput(
                recordId = "watch-rec-$index",
                originPackageName = "com.wear.watch",
                lastModifiedTimeMs = ts,
                sampleTimeMs = ts,
                beatsPerMinute = 70L + (index % 20),
            )
        }

    @Test
    fun clearDuringInFlightSyncAbortsWithoutWritingStoreOrEnqueuingSteps() = runTest {
        val store = FakeStore(
            HealthConnectStoredState(
                linkedUserId = "user-a",
                linkedAtMs = linkedAtMs,
                lastSyncedScopesCsv = "Steps,HeartRate",
            ),
        )
        val enteredAggregate = CompletableDeferred<Unit>()
        val releaseAggregate = CompletableDeferred<Unit>()
        val platform = FakePlatform(
            onAggregateSteps = { _, _ ->
                enteredAggregate.complete(Unit)
                releaseAggregate.await()
                6_400
            },
        )
        val backend = FakeBackend(initialUserId = "user-a")
        val hub = HealthConnectHub(
            store = store,
            platform = platform,
            backend = backend,
            clock = { syncTimeMs },
            zoneProvider = { zone },
        )

        val syncDeferred = async { hub.syncNow(syncTimeMs) }
        enteredAggregate.await()

        val clearDeferred = async { hub.clear() }
        // Let clear() bump the generation counter and queue on syncMutex before releasing aggregateSteps.
        testScheduler.runCurrent()
        releaseAggregate.complete(Unit)

        val outcome = syncDeferred.await()
        clearDeferred.await()

        assertEquals(HealthConnectSyncOutcome.Skipped, outcome)
        assertEquals(0, store.updateTodayStepsCalls)
        assertEquals(0, store.updateHrCursorCalls)
        assertEquals(0, store.updateLastSyncAtCalls)
        assertEquals(0, backend.enqueueTodaySyncCalls)
        assertEquals(HealthConnectStoredState(), store.current())
    }

    @Test
    fun unlinkDuringInFlightSyncDoesNotResurrectStateOrEnqueueSteps() = runTest {
        val store = FakeStore(
            HealthConnectStoredState(
                linkedUserId = "user-a",
                linkedAtMs = linkedAtMs,
                lastSyncedScopesCsv = "Steps,HeartRate",
            ),
        )
        val enteredHrFetch = CompletableDeferred<Unit>()
        val releaseHrFetch = CompletableDeferred<Unit>()
        val platform = FakePlatform(
            permissions = setOf(HealthConnectHub.READ_HEART_RATE),
            onFetchHeartRate = { _, _, _ ->
                enteredHrFetch.complete(Unit)
                releaseHrFetch.await()
                HcHeartRateFetchResult(makeSamples(3, linkedAtMs + 60_000L), "tok-2")
            },
        )
        val backend = FakeBackend(initialUserId = "user-a")
        val hub = HealthConnectHub(
            store = store,
            platform = platform,
            backend = backend,
            clock = { syncTimeMs },
            zoneProvider = { zone },
        )

        val syncDeferred = async { hub.syncNow(syncTimeMs) }
        enteredHrFetch.await()

        val unlinkDeferred = async { hub.setLinked(false) }
        testScheduler.runCurrent()
        releaseHrFetch.complete(Unit)

        assertEquals(HealthConnectSyncOutcome.Skipped, syncDeferred.await())
        assertTrue(unlinkDeferred.await())
        assertEquals(0, backend.uploadedChunks.size)
        assertEquals(0, store.updateHrCursorCalls)
        assertEquals(0, store.updateLastSyncAtCalls)
        assertNull(store.current().linkedUserId)
    }

    @Test
    fun accountSwitchDuringInFlightSyncNeverWritesAccountADataUnderAccountB() = runTest {
        val store = FakeStore(
            HealthConnectStoredState(
                linkedUserId = "user-a",
                linkedAtMs = linkedAtMs,
                lastSyncedScopesCsv = "Steps",
            ),
        )
        val enteredAggregate = CompletableDeferred<Unit>()
        val releaseAggregate = CompletableDeferred<Unit>()
        val platform = FakePlatform(
            permissions = setOf(HealthConnectHub.READ_STEPS),
            onAggregateSteps = { _, _ ->
                enteredAggregate.complete(Unit)
                releaseAggregate.await()
                9_500
            },
        )
        val backend = FakeBackend(initialUserId = "user-a")
        val hub = HealthConnectHub(
            store = store,
            platform = platform,
            backend = backend,
            clock = { syncTimeMs },
            zoneProvider = { zone },
        )

        val syncDeferred = async { hub.syncNow(syncTimeMs) }
        enteredAggregate.await()

        // Account switches to user-b and links user-b while user-a's IPC call is suspended.
        backend.userFlow.value = "user-b"
        val linkBDeferred = async { hub.setLinked(true) }
        testScheduler.runCurrent()
        releaseAggregate.complete(Unit)

        assertEquals(HealthConnectSyncOutcome.Skipped, syncDeferred.await())
        assertTrue(linkBDeferred.await())
        assertEquals(0, store.updateTodayStepsCalls)
        assertEquals(0, store.updateLastSyncAtCalls)
        assertEquals(0, backend.enqueueTodaySyncCalls)
        assertEquals("user-b", store.current().linkedUserId)
        assertEquals(0, store.current().hcTodaySteps)
    }

    @Test
    fun sessionEndedDuringInFlightSyncAbortsWithoutMutatingStore() = runTest {
        val store = FakeStore(
            HealthConnectStoredState(
                linkedUserId = "user-a",
                linkedAtMs = linkedAtMs,
                lastSyncedScopesCsv = "Steps",
            ),
        )
        val enteredAggregate = CompletableDeferred<Unit>()
        val releaseAggregate = CompletableDeferred<Unit>()
        val platform = FakePlatform(
            permissions = setOf(HealthConnectHub.READ_STEPS),
            onAggregateSteps = { _, _ ->
                enteredAggregate.complete(Unit)
                releaseAggregate.await()
                5_000
            },
        )
        val backend = FakeBackend(initialUserId = "user-a")
        val hub = HealthConnectHub(
            store = store,
            platform = platform,
            backend = backend,
            clock = { syncTimeMs },
            zoneProvider = { zone },
        )

        val syncDeferred = async { hub.syncNow(syncTimeMs) }
        enteredAggregate.await()
        hub.onSessionEnded()
        releaseAggregate.complete(Unit)

        assertEquals(HealthConnectSyncOutcome.Skipped, syncDeferred.await())
        assertEquals(0, store.updateTodayStepsCalls)
        assertEquals(0, store.updateLastSyncAtCalls)
        assertEquals(0, backend.enqueueTodaySyncCalls)
        // Same-user link persists across session expiry so returning user remains opted in.
        assertEquals("user-a", store.current().linkedUserId)
    }

    @Test
    fun heartRateBatchFailureReturnsFailedWithoutAdvancingLastSyncOrThrottlingRetry() = runTest {
        val store = FakeStore(
            HealthConnectStoredState(
                linkedUserId = "user-a",
                linkedAtMs = linkedAtMs,
                lastSyncedHrInstantMs = linkedAtMs,
                hrChangesToken = "tok-initial",
                lastSyncedScopesCsv = "HeartRate",
            ),
        )
        val platform = FakePlatform(
            permissions = setOf(HealthConnectHub.READ_HEART_RATE),
            onFetchHeartRate = { _, _, _ ->
                HcHeartRateFetchResult(makeSamples(5, linkedAtMs + 60_000L), "tok-after")
            },
        )
        var shouldFail = true
        val backend = FakeBackend(
            initialUserId = "user-a",
            onUploadHeartRateBatch = {
                if (shouldFail) {
                    ApiResult.Failure(ApiError(ApiError.NETWORK, "timeout"))
                } else {
                    ApiResult.Success(Unit)
                }
            },
        )
        val hub = HealthConnectHub(
            store = store,
            platform = platform,
            backend = backend,
            clock = { syncTimeMs },
            zoneProvider = { zone },
        )

        val firstOutcome = hub.syncForegroundIfNeeded(syncTimeMs)
        assertEquals(HealthConnectSyncOutcome.Failed, firstOutcome)
        assertNull(store.current().lastSyncAtMs)
        assertEquals(linkedAtMs, store.current().lastSyncedHrInstantMs)
        assertEquals("tok-initial", store.current().hrChangesToken)

        // Because lastSyncAtMs and lastAutoSyncAtMs did not advance on failure, a retry 10s later runs immediately.
        shouldFail = false
        val retryTimeMs = syncTimeMs + 10_000L
        val retryOutcome = hub.syncForegroundIfNeeded(retryTimeMs)
        assertEquals(HealthConnectSyncOutcome.Synced(stepsToday = null, heartRateSamplesUploaded = 5), retryOutcome)
        assertEquals(retryTimeMs, store.current().lastSyncAtMs)
        assertEquals("tok-after", store.current().hrChangesToken)
    }

    @Test
    fun multiChunkHeartRatePartialFailureAdvancesCursorOnlyThroughSucceededChunkAndFailsSync() = runTest {
        val store = FakeStore(
            HealthConnectStoredState(
                linkedUserId = "user-a",
                linkedAtMs = linkedAtMs,
                lastSyncedHrInstantMs = linkedAtMs,
                hrChangesToken = "tok-before",
                lastSyncedScopesCsv = "HeartRate",
            ),
        )
        val sampleBaseMs = linkedAtMs + 10_000L
        val allSamples = makeSamples(650, sampleBaseMs)
        val expectedChunk0EndMs = sampleBaseMs + 499 * 1_000L

        val platform = FakePlatform(
            permissions = setOf(HealthConnectHub.READ_HEART_RATE),
            onFetchHeartRate = { _, _, _ ->
                HcHeartRateFetchResult(allSamples, "tok-next")
            },
        )
        var calls = 0
        val backend = FakeBackend(
            initialUserId = "user-a",
            onUploadHeartRateBatch = {
                calls++
                if (calls == 1) ApiResult.Success(Unit) else throw IOException("socket reset")
            },
        )
        val hub = HealthConnectHub(
            store = store,
            platform = platform,
            backend = backend,
            clock = { syncTimeMs },
            zoneProvider = { zone },
        )

        val outcome = hub.syncNow(syncTimeMs)

        assertEquals(HealthConnectSyncOutcome.Failed, outcome)
        assertEquals(2, backend.uploadedChunks.size)
        assertEquals(500, backend.uploadedChunks[0].size)
        assertEquals(150, backend.uploadedChunks[1].size)
        // Cursor advanced strictly through contiguous succeeded chunk 0 and kept prior token so chunk 1 retries.
        assertEquals(expectedChunk0EndMs, store.current().lastSyncedHrInstantMs)
        assertEquals("tok-before", store.current().hrChangesToken)
        assertNull(store.current().lastSyncAtMs)
    }
}
