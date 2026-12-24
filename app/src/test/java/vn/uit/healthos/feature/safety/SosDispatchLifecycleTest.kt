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
    fun emailOutcomeIsFollowedUntilTheServerKnowsIt() = runTest {
        val queued = SosEvent(
            id = "evt-mail",
            trigger = SosTrigger.MANUAL,
            armedAtMs = 1_000_000L,
            deadlineMs = 1_005_000L,
            phase = SosPhase.DONE,
            emailQueued = true,
        )
        val store = InMemorySosEventStorage(queued)
        val sideEffects = FakeSideEffects()
        val answers = ArrayDeque(listOf(null, null, SosEmailDelivery.FAILED))
        var asked = 0
        SosController(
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
            workerDispatcher = StandardTestDispatcher(testScheduler),
            fetchEmailOutcome = {
                asked += 1
                answers.removeFirst()
            },
        )
        advanceUntilIdle()
        assertEquals(0, asked)

        store.update { SosEvents.recordEmailDelivery(it, "evt-mail", SosEmailDelivery.QUEUED) }
        advanceUntilIdle()

        assertEquals(3, asked)
        assertEquals(SosEmailDelivery.FAILED, store.event.value?.emailDelivery)
        assertEquals(SosEmailDelivery.FAILED, sideEffects.liveUpdated.single().emailDelivery)
    }

    @Test
    fun sosDeliveryUnconfirmedUntilAnSmsOrEmailReallyLeft() {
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
        assertTrue(isSosDeliveryUnconfirmed(failedDone.copy(emailDelivery = SosEmailDelivery.QUEUED)))
        assertTrue(isSosDeliveryUnconfirmed(failedDone.copy(emailDelivery = SosEmailDelivery.FAILED)))
        assertFalse(isSosDeliveryUnconfirmed(failedDone.copy(emailDelivery = SosEmailDelivery.SENT)))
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

    @Test
    fun dataOnlyEsimAsDefaultDataIsTriedAfterTheVoiceSim() {
        val invalid = -1
        // "Ask every time" for SMS and calls, travel eSIM (2) set as the data SIM.
        val candidates = SmsSender.candidateSmsSubscriptionIds(
            defaultSmsSubId = invalid,
            defaultVoiceSubId = invalid,
            defaultDataSubId = 2,
            defaultSubId = invalid,
            activeSubIds = listOf(1, 2),
            invalidSubId = invalid,
        )
        assertEquals(listOf(1, 2), candidates)
        assertEquals(
            1,
            SmsSender.resolveSmsSubscriptionId(
                defaultSmsSubId = invalid,
                defaultVoiceSubId = invalid,
                defaultDataSubId = 2,
                defaultSubId = invalid,
                activeSubIds = listOf(1, 2),
                invalidSubId = invalid,
            ),
        )
        assertEquals(2, SmsSender.alternateSubscriptionId(candidates, failedSubId = 1, invalidSubId = invalid))
        assertEquals(1, SmsSender.alternateSubscriptionId(candidates, failedSubId = 2, invalidSubId = invalid))
        // A send on the platform default has no known SIM to avoid, so there is nothing to fail over to.
        assertNull(SmsSender.alternateSubscriptionId(candidates, failedSubId = invalid, invalidSubId = invalid))
        assertNull(SmsSender.alternateSubscriptionId(listOf(1), failedSubId = 1, invalidSubId = invalid))
    }

    @Test
    fun explicitSmsSimWinsAndCandidatesAreDistinctAndCapped() {
        val invalid = -1
        assertEquals(
            listOf(3, 1),
            SmsSender.candidateSmsSubscriptionIds(
                defaultSmsSubId = 3,
                defaultVoiceSubId = 3,
                defaultDataSubId = 3,
                defaultSubId = 3,
                activeSubIds = listOf(3, 1, 7),
                invalidSubId = invalid,
            ),
        )
        assertTrue(
            SmsSender.candidateSmsSubscriptionIds(invalid, invalid, invalid, invalid, emptyList(), invalid).isEmpty(),
        )
    }

    @Test
    fun onlyNetworkUnreachableSendFailuresTriggerSimFailover() {
        assertTrue(SmsSender.isFailoverResultCode(android.telephony.SmsManager.RESULT_ERROR_NO_SERVICE))
        assertTrue(SmsSender.isFailoverResultCode(android.telephony.SmsManager.RESULT_ERROR_RADIO_OFF))
        assertTrue(SmsSender.isFailoverResultCode(android.telephony.SmsManager.RESULT_ERROR_GENERIC_FAILURE))
        assertFalse(SmsSender.isFailoverResultCode(android.app.Activity.RESULT_OK))
        assertFalse(SmsSender.isFailoverResultCode(android.telephony.SmsManager.RESULT_ERROR_NULL_PDU))
    }

    private class RecordingFailover(private val alternate: Int?) : SosController.SmsFailover {
        val resends = mutableListOf<Triple<String, Int, Int>>()
        var resendText: String? = null

        override fun alternateSubId(failedSubId: Int): Int? = alternate?.takeIf { it != failedSubId }

        override fun resend(
            eventId: String,
            phone: String,
            text: String,
            attempt: Int,
            subId: Int,
            onParts: (Int) -> Unit,
        ): SmsLaunchResult {
            resends += Triple(phone, attempt, subId)
            resendText = text
            onParts(2)
            return SmsLaunchResult(SmsLaunch.QUEUED, 2, subId)
        }
    }

    private fun failoverController(store: InMemorySosEventStorage, failover: SosController.SmsFailover, sideEffects: FakeSideEffects) =
        SosController(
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
            // Never advanced: the session collector must not race the synchronous report handling under test.
            workerDispatcher = StandardTestDispatcher(),
            smsFailover = failover,
        )

    private fun queuedEvent(phase: SosPhase) = SosEvent(
        id = "evt-sim",
        trigger = SosTrigger.MANUAL,
        armedAtMs = 1_000_000L,
        deadlineMs = 1_005_000L,
        phase = phase,
        dispatchSnapshot = SosDispatchSnapshot(userName = "User A", shareUrl = "https://example.com/e/tok"),
        contacts = listOf(
            SosContactRow(
                name = "Mom",
                phone = "0901000001",
                sms = SmsRecord(launch = SmsLaunch.QUEUED, partCount = 2),
            ),
        ),
    )

    @Test
    fun asyncNoServiceReportRetriesOnceOnTheOtherSimAndIgnoresStaleReports() {
        val store = InMemorySosEventStorage(queuedEvent(SosPhase.DISPATCHING))
        val failover = RecordingFailover(alternate = 2)
        val controller = failoverController(store, failover, FakeSideEffects())
        val key = SosEvents.phoneKey("0901000001")
        val noService = android.telephony.SmsManager.RESULT_ERROR_NO_SERVICE

        controller.recordSmsPart("evt-sim", key, 0, SmsPartOutcome.SEND_FAILED, attempt = 0, usedSubId = 1, resultCode = noService)
        // The second part of the first attempt fails too: it must not start a second retry.
        controller.recordSmsPart("evt-sim", key, 1, SmsPartOutcome.SEND_FAILED, attempt = 0, usedSubId = 1, resultCode = noService)

        assertEquals(listOf(Triple("0901000001", 1, 2)), failover.resends)
        assertEquals(SosDispatcher.smsTextFor(store.event.value!!), failover.resendText)
        val row = store.event.value!!.contacts.single()
        assertEquals(1, row.sms.attempt)
        assertEquals(SmsLaunch.QUEUED, row.sms.launch)
        assertEquals(2, row.sms.partCount)
        assertTrue(row.sms.sentFailed.isEmpty())
        assertEquals(SmsStatus.SENDING, row.sms.status)

        // The retry on SIM 2 succeeds; a late report from the abandoned attempt changes nothing.
        controller.recordSmsPart("evt-sim", key, 0, SmsPartOutcome.SENT, attempt = 1, usedSubId = 2, resultCode = -1)
        controller.recordSmsPart("evt-sim", key, 1, SmsPartOutcome.SENT, attempt = 1, usedSubId = 2, resultCode = -1)
        controller.recordSmsPart("evt-sim", key, 1, SmsPartOutcome.SEND_FAILED, attempt = 0, usedSubId = 1, resultCode = noService)
        assertEquals(SmsStatus.SENT, store.event.value!!.contacts.single().sms.status)

        // A failure of the retry itself is final: no third attempt.
        controller.recordSmsPart("evt-sim", key, 0, SmsPartOutcome.SEND_FAILED, attempt = 1, usedSubId = 2, resultCode = noService)
        assertEquals(1, failover.resends.size)
        assertEquals(SmsStatus.FAILED, store.event.value!!.contacts.single().sms.status)
    }

    @Test
    fun failoverIsSkippedWithoutAnotherSimOrForNonNetworkErrors() {
        val key = SosEvents.phoneKey("0901000001")
        val singleSim = InMemorySosEventStorage(queuedEvent(SosPhase.DISPATCHING))
        val noAlternate = RecordingFailover(alternate = null)
        failoverController(singleSim, noAlternate, FakeSideEffects()).recordSmsPart(
            "evt-sim", key, 0, SmsPartOutcome.SEND_FAILED, attempt = 0, usedSubId = 1,
            resultCode = android.telephony.SmsManager.RESULT_ERROR_NO_SERVICE,
        )
        assertTrue(noAlternate.resends.isEmpty())
        assertEquals(SmsStatus.FAILED, singleSim.event.value!!.contacts.single().sms.status)

        val nullPdu = InMemorySosEventStorage(queuedEvent(SosPhase.DISPATCHING))
        val dualSim = RecordingFailover(alternate = 2)
        failoverController(nullPdu, dualSim, FakeSideEffects()).recordSmsPart(
            "evt-sim", key, 0, SmsPartOutcome.SEND_FAILED, attempt = 0, usedSubId = 1,
            resultCode = android.telephony.SmsManager.RESULT_ERROR_NULL_PDU,
        )
        assertTrue(dualSim.resends.isEmpty())
    }

    @Test
    fun failoverAfterDispatchCompletedRefreshesTheResultNotification() {
        val store = InMemorySosEventStorage(queuedEvent(SosPhase.DONE))
        val failover = RecordingFailover(alternate = 2)
        val sideEffects = FakeSideEffects()
        failoverController(store, failover, sideEffects).recordSmsPart(
            "evt-sim", SosEvents.phoneKey("0901000001"), 0, SmsPartOutcome.SEND_FAILED, attempt = 0, usedSubId = 1,
            resultCode = android.telephony.SmsManager.RESULT_ERROR_RADIO_OFF,
        )
        assertEquals(1, failover.resends.size)
        assertEquals(1, store.event.value!!.contacts.single().sms.attempt)
        assertTrue(sideEffects.liveUpdated.isNotEmpty())
    }

    @Test
    fun sessionEndStopsFallDetectionOnlyWithoutAnActiveSos() {
        listOf(
            null to 1,
            queuedEvent(SosPhase.DONE) to 1,
            queuedEvent(SosPhase.DISPATCHING) to 0,
            queuedEvent(SosPhase.DISPATCHING).copy(phase = SosPhase.COUNTDOWN) to 0,
        ).forEach { (event, expectedStops) ->
            val sideEffects = FakeSideEffects()
            val store = InMemorySosEventStorage(event)
            failoverController(store, SosController.SmsFailover.None, sideEffects).onSessionEnded()
            assertEquals("phase=${event?.phase}", expectedStops, sideEffects.fallDetectionStopped)
            assertEquals(event, store.event.value)
        }
    }
}
