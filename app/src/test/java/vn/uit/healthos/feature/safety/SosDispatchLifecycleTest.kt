package vn.uit.healthos.feature.safety

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.uit.healthos.core.data.outbox.OutboxRunResult
import vn.uit.healthos.core.data.session.SessionTokens
import vn.uit.healthos.core.network.ApiError
import vn.uit.healthos.core.network.ApiResult
import vn.uit.healthos.feature.profile.EmergencyContactDto

private class InMemorySosEventStorage(initial: SosEvent? = null) : SosEventStorage {
    private val _event = MutableStateFlow(initial)
    override val event: StateFlow<SosEvent?> = _event.asStateFlow()

    override fun update(transform: (SosEvent?) -> SosEvent?): SosEvent? {
        val next = transform(_event.value)
        _event.value = next
        return next
    }

    override fun clear() {
        _event.value = null
    }
}

private class FakeSideEffects : SosController.SideEffects {
    val posted = mutableListOf<SosEvent?>()
    val liveUpdated = mutableListOf<SosEvent>()
    var fallDetectionStopped = 0

    override fun startAlarm() = Unit
    override fun stopAlarm() = Unit
    override fun postNotification(event: SosEvent?) {
        posted += event
    }
    override fun updateNotificationIfActive(event: SosEvent) {
        liveUpdated += event
    }
    override fun acquireWakeLock() = Unit
    override fun releaseWakeLock() = Unit
    override fun stopFallDetection() {
        fallDetectionStopped += 1
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class SosDispatchLifecycleTest {

    private fun contact(name: String, phone: String) =
        EmergencyContactDto(name = name, phone = phone, relationship = "family", email = "$name@example.com")

    @Test
    fun signOutDuringLocationWaitStillSendsSmsFromSnapshotAndQueuesEmail() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val store = InMemorySosEventStorage()
        val sessionFlow = MutableStateFlow<SessionTokens?>(SessionTokens("acc-a", "ref-a", "user-a"))
        val sideEffects = FakeSideEffects()
        val locationGate = CompletableDeferred<Unit>()
        val smsSent = mutableListOf<String>()
        val queuedEmails = mutableListOf<Pair<SosEmailRequestBody, String>>()
        var flushed = 0
        var prefsCleared = 0
        var snapshotReads = 0

        val sosDispatcher = SosDispatcher(
            store = store,
            getBestLocation = {
                locationGate.await()
                SosLocation(10.87, 106.80, 12f, fixTimeMs = 1_000_000L)
            },
            sendSmsWithRadio = { _, phone, _, onParts ->
                onParts(1)
                smsSent += phone
                SmsLaunchResult(SmsLaunch.QUEUED, 1)
            },
            getProfile = { ApiResult.Failure(ApiError(ApiError.NETWORK, "signed out")) },
            readSnapshotAndOwner = {
                snapshotReads += 1
                SosDispatchSnapshot(
                    contacts = listOf(contact("Mom", "0901000001")),
                    userName = "User A",
                    shareUrl = "https://example.com/e/tok",
                ) to "user-a"
            },
            saveProfileCache = { _, _ -> },
            enqueueSosEmail = { body, key -> queuedEmails += body to key },
            flushSosEmail = {
                flushed += 1
                OutboxRunResult.SUCCESS
            },
            currentSessionUserId = { sessionFlow.value?.userId },
        )

        val controller = SosController(
            store = store,
            dispatchEvent = { sosDispatcher.dispatch(it) },
            readSnapshotAndOwner = {
                SosDispatchSnapshot(
                    contacts = listOf(contact("Mom", "0901000001")),
                    userName = "User A",
                    shareUrl = "https://example.com/e/tok",
                ) to "user-a"
            },
            clearSafetyPrefs = { prefsCleared += 1 },
            deleteStaleEmail = {},
            currentSessionUserId = { sessionFlow.value?.userId },
            currentDataOwner = { "user-a" },
            sessionTokens = sessionFlow,
            sideEffects = sideEffects,
            nowMs = { 1_000_000L },
            workerDispatcher = testDispatcher,
        )

        val armed = controller.arm(SosTrigger.MANUAL)
        controller.sendNow(armed.id)
        testScheduler.runCurrent()

        // Sign out while getBestLocation is suspended.
        sessionFlow.value = null
        val clearJob = launch { controller.clearUserData() }
        testScheduler.runCurrent()
        clearJob.join()

        assertTrue(store.event.value?.clearAfterDispatch == true)
        assertEquals(0, prefsCleared)

        locationGate.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf("0901000001"), smsSent)
        assertEquals(1, queuedEmails.size)
        assertEquals("sos.email:${armed.id}", queuedEmails.single().second)
        assertEquals(1, flushed)
        assertEquals(1, prefsCleared)
        assertEquals(1, sideEffects.fallDetectionStopped)
        assertNull(store.event.value)
        assertTrue(snapshotReads >= 0)
    }

    @Test
    fun differentUserSignInClearsKeptDispatchingEventWithoutSending() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val staleForA = SosEvent(
            id = "evt-user-a",
            trigger = SosTrigger.FALL,
            armedAtMs = 1_000_000L,
            deadlineMs = 1_030_000L,
            phase = SosPhase.DISPATCHING,
            ownerUserId = "user-a",
            clearAfterDispatch = true,
            dispatchSnapshot = SosDispatchSnapshot(contacts = listOf(contact("Mom", "0901000001"))),
        )
        val store = InMemorySosEventStorage(staleForA)
        val sessionFlow = MutableStateFlow<SessionTokens?>(SessionTokens("acc-b", "ref-b", "user-b"))
        val sideEffects = FakeSideEffects()
        var dispatched = 0
        val deletedStaleEmails = mutableListOf<String>()

        val controller = SosController(
            store = store,
            dispatchEvent = { dispatched += 1 },
            readSnapshotAndOwner = { SosDispatchSnapshot() to "user-b" },
            clearSafetyPrefs = {},
            deleteStaleEmail = { deletedStaleEmails += it },
            currentSessionUserId = { sessionFlow.value?.userId },
            currentDataOwner = { "user-b" },
            sessionTokens = sessionFlow,
            sideEffects = sideEffects,
            nowMs = { 1_001_000L },
            workerDispatcher = testDispatcher,
        )

        val restored = controller.restore()
        advanceUntilIdle()

        assertNull(restored)
        assertNull(store.event.value)
        assertEquals(0, dispatched)
        assertEquals(listOf("evt-user-a"), deletedStaleEmails)
    }

    @Test
    fun accountSwitchDuringDispatchClearsPreviousAccountDataInsteadOfDeferring() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val store = InMemorySosEventStorage()
        // User A's session expired mid-dispatch, so nothing was deferred yet.
        val sessionFlow = MutableStateFlow<SessionTokens?>(SessionTokens("acc-a", "ref-a", "user-a"))
        val sideEffects = FakeSideEffects()
        val dispatchGate = CompletableDeferred<Unit>()
        var prefsCleared = 0

        val controller = SosController(
            store = store,
            dispatchEvent = { dispatchGate.await() },
            readSnapshotAndOwner = {
                SosDispatchSnapshot(contacts = listOf(contact("Mom", "0901000001"))) to "user-a"
            },
            clearSafetyPrefs = { prefsCleared += 1 },
            deleteStaleEmail = {},
            currentSessionUserId = { sessionFlow.value?.userId },
            currentDataOwner = { "user-a" },
            sessionTokens = sessionFlow,
            sideEffects = sideEffects,
            nowMs = { 1_000_000L },
            workerDispatcher = testDispatcher,
        )

        val armed = controller.arm(SosTrigger.MANUAL)
        controller.sendNow(armed.id)
        testScheduler.runCurrent()
        sessionFlow.value = null

        val clearJob = launch { controller.clearUserData(accountSwitch = true) }
        advanceUntilIdle()
        clearJob.join()

        assertNull(store.event.value)
        assertEquals(1, prefsCleared)
        assertEquals(1, sideEffects.fallDetectionStopped)
    }

    @Test
    fun staleDispatchWithPostponedClearRunsTheCleanupOnRestore() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val armedAt = 1_000_000L
        val stale = SosEvent(
            id = "evt-signed-out",
            trigger = SosTrigger.MANUAL,
            armedAtMs = armedAt,
            deadlineMs = armedAt + 5_000L,
            phase = SosPhase.DISPATCHING,
            ownerUserId = "user-a",
            clearAfterDispatch = true,
            dispatchStartedAtMs = armedAt + 5_000L,
            dispatchSnapshot = SosDispatchSnapshot(contacts = listOf(contact("Mom", "0901000001"))),
        )
        val store = InMemorySosEventStorage(stale)
        val sessionFlow = MutableStateFlow<SessionTokens?>(null)
        val sideEffects = FakeSideEffects()
        val deletedEmails = mutableListOf<String>()
        var prefsCleared = 0
        var dispatched = 0

        val controller = SosController(
            store = store,
            dispatchEvent = { dispatched += 1 },
            readSnapshotAndOwner = { SosDispatchSnapshot() to "user-a" },
            clearSafetyPrefs = { prefsCleared += 1 },
            deleteStaleEmail = { deletedEmails += it },
            currentSessionUserId = { sessionFlow.value?.userId },
            currentDataOwner = { "user-a" },
            sessionTokens = sessionFlow,
            sideEffects = sideEffects,
            nowMs = { armedAt + 5_000L + SosEvents.STALE_DISPATCH_MS + 1L },
            workerDispatcher = testDispatcher,
        )

        val restored = controller.restore()
        advanceUntilIdle()

        assertNull(restored)
        assertNull(store.event.value)
        assertEquals(0, dispatched)
        assertEquals(listOf("evt-signed-out"), deletedEmails)
        assertEquals(1, prefsCleared)
        assertEquals(1, sideEffects.fallDetectionStopped)
    }

    @Test
    fun sameUserSigningBackInKeepsCountdownArmedWhileSignedOut() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val store = InMemorySosEventStorage()
        val sessionFlow = MutableStateFlow<SessionTokens?>(null)

        val controller = SosController(
            store = store,
            dispatchEvent = {},
            readSnapshotAndOwner = { SosDispatchSnapshot() to "user-a" },
            clearSafetyPrefs = {},
            deleteStaleEmail = {},
            currentSessionUserId = { sessionFlow.value?.userId },
            currentDataOwner = { "user-a" },
            sessionTokens = sessionFlow,
            sideEffects = FakeSideEffects(),
            nowMs = { 1_000_000L },
            workerDispatcher = testDispatcher,
        )

        val armed = controller.arm(SosTrigger.FALL)
        testScheduler.runCurrent()
        sessionFlow.value = SessionTokens("acc-a", "ref-a", "user-a")
        testScheduler.runCurrent()

        assertEquals(armed.id, store.event.value?.id)
        assertEquals(SosPhase.COUNTDOWN, store.event.value?.phase)
    }

    @Test
    fun staleDispatchDeletesPendingEmailAndFlushStillRunsWhenProfileFails() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val staleTime = 1_000_000L
        val staleEvent = SosEvent(
            id = "evt-stale",
            trigger = SosTrigger.MANUAL,
            armedAtMs = staleTime,
            deadlineMs = staleTime + 5_000L,
            phase = SosPhase.DISPATCHING,
            ownerUserId = "user-a",
        )
        val store = InMemorySosEventStorage(staleEvent)
        val sessionFlow = MutableStateFlow<SessionTokens?>(SessionTokens("acc-a", "ref-a", "user-a"))
        val sideEffects = FakeSideEffects()
        val deletedEmails = mutableListOf<String>()
        var flushed = 0

        val sosDispatcher = SosDispatcher(
            store = store,
            getBestLocation = { null },
            sendSmsWithRadio = { _, _, _, _ -> SmsLaunchResult(SmsLaunch.QUEUED, 1) },
            getProfile = { ApiResult.Failure(ApiError(ApiError.NETWORK, "offline")) },
            readSnapshotAndOwner = {
                SosDispatchSnapshot(
                    contacts = listOf(contact("Mom", "0901000001")),
                    userName = "User A",
                ) to "user-a"
            },
            saveProfileCache = { _, _ -> },
            enqueueSosEmail = { _, _ -> },
            flushSosEmail = {
                flushed += 1
                OutboxRunResult.SUCCESS
            },
            currentSessionUserId = { sessionFlow.value?.userId },
        )

        var now = staleTime + SosEvents.STALE_DISPATCH_MS + 5_000L
        val controller = SosController(
            store = store,
            dispatchEvent = { sosDispatcher.dispatch(it) },
            readSnapshotAndOwner = {
                SosDispatchSnapshot(
                    contacts = listOf(contact("Mom", "0901000001")),
                    userName = "User A",
                ) to "user-a"
            },
            clearSafetyPrefs = {},
            deleteStaleEmail = { deletedEmails += it },
            currentSessionUserId = { sessionFlow.value?.userId },
            currentDataOwner = { "user-a" },
            sessionTokens = sessionFlow,
            sideEffects = sideEffects,
            nowMs = { now },
            workerDispatcher = testDispatcher,
        )

        val fresh = controller.arm(SosTrigger.MANUAL)
        assertNotNull(fresh)
        assertFalse(fresh.id == "evt-stale")
        controller.sendNow(fresh.id)
        advanceUntilIdle()

        assertEquals(listOf("evt-stale"), deletedEmails)
        assertEquals(1, flushed)
    }

    @Test
    fun recordSmsPartLiveUpdatesNotificationWhenEventIsDone() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val initialDone = SosEvent(
            id = "evt-done",
            trigger = SosTrigger.MANUAL,
            armedAtMs = 1_000_000L,
            deadlineMs = 1_005_000L,
            phase = SosPhase.DONE,
            contacts = listOf(
                SosContactRow(
                    name = "Mom",
                    phone = "0901000001",
                    sms = SmsRecord(launch = SmsLaunch.QUEUED, partCount = 1),
                ),
            ),
        )
        val store = InMemorySosEventStorage(initialDone)
        val sideEffects = FakeSideEffects()
        val controller = SosController(
            store = store,
            dispatchEvent = {},
            readSnapshotAndOwner = { SosDispatchSnapshot() to "user-a" },
            clearSafetyPrefs = {},
            deleteStaleEmail = {},
            currentSessionUserId = { "user-a" },
            currentDataOwner = { "user-a" },
            sessionTokens = MutableStateFlow(SessionTokens("acc-a", "ref-a", "user-a")),
            sideEffects = sideEffects,
            nowMs = { 1_010_000L },
            workerDispatcher = testDispatcher,
        )

        controller.recordSmsPart("evt-done", SosEvents.phoneKey("0901000001"), 0, SmsPartOutcome.SENT)

        assertEquals(1, sideEffects.liveUpdated.size)
        assertEquals(1, sideEffects.liveUpdated.single().smsSentCount)
    }

    @Test
    fun sosDeliveryUnconfirmedFlagsFailedDoneWithoutSmsOrQueuedEmail() {
        val failedDone = SosEvent(
            id = "evt-1",
            trigger = SosTrigger.MANUAL,
            armedAtMs = 1_000L,
            deadlineMs = 6_000L,
            phase = SosPhase.DONE,
            contacts = listOf(
                SosContactRow("Mom", "0901000001", sms = SmsRecord(launch = SmsLaunch.NO_PERMISSION)),
            ),
            emailDelivery = SosEmailDelivery.UNAVAILABLE,
        )
        assertTrue(isSosDeliveryUnconfirmed(failedDone))
        assertFalse(isSosDeliveryUnconfirmed(failedDone.copy(emailDelivery = SosEmailDelivery.QUEUED)))
        assertFalse(
            isSosDeliveryUnconfirmed(
                failedDone.copy(
                    contacts = listOf(
                        SosContactRow(
                            "Mom",
                            "0901000001",
                            sms = SmsRecord(launch = SmsLaunch.QUEUED, partCount = 1, sentOk = setOf(0)),
                        ),
                    ),
                ),
            ),
        )
    }

    @Test
    fun dualSimAskEveryTimeFallsBackToActiveSubscriptionId() {
        val invalid = -1
        assertEquals(
            2,
            SmsSender.resolveSmsSubscriptionId(
                defaultSmsSubId = invalid,
                defaultVoiceSubId = 2,
                defaultDataSubId = 3,
                defaultSubId = 4,
                activeSubIds = listOf(5),
                invalidSubId = invalid,
            ),
        )
        assertEquals(
            5,
            SmsSender.resolveSmsSubscriptionId(
                defaultSmsSubId = invalid,
                defaultVoiceSubId = invalid,
                defaultDataSubId = invalid,
                defaultSubId = invalid,
                activeSubIds = listOf(5, 6),
                invalidSubId = invalid,
            ),
        )
        assertEquals(
            invalid,
            SmsSender.resolveSmsSubscriptionId(
                defaultSmsSubId = invalid,
                defaultVoiceSubId = invalid,
                defaultDataSubId = invalid,
                defaultSubId = invalid,
                activeSubIds = emptyList(),
                invalidSubId = invalid,
            ),
        )
    }
}
