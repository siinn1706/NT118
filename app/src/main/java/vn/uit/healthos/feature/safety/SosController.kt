package vn.uit.healthos.feature.safety

import android.content.Context
import android.media.AudioAttributes
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build
import android.os.PowerManager
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import vn.uit.healthos.core.data.outbox.OutboxRepository
import vn.uit.healthos.core.data.outbox.OutboxRetention
import vn.uit.healthos.core.data.session.AppPreferencesRepository
import vn.uit.healthos.core.data.session.SessionTokens
import vn.uit.healthos.core.data.session.TokenStore
import vn.uit.healthos.core.network.ApiResult
import vn.uit.healthos.core.network.apiCall
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Owns the SOS lifecycle outside any Activity: countdown timer, alarm, wake lock, notification and dispatch.
 * State lives in [SosEventStore], keyed by the event id, so UI recreation never restarts or re-sends anything.
 * The process is kept alive by a foreground service: [FallDetectionService] for falls, [SosAlertService] otherwise.
 */
@Singleton
class SosController internal constructor(
    private val store: SosEventStorage,
    private val dispatchEvent: suspend (String) -> Unit,
    private val readSnapshotAndOwner: suspend () -> Pair<SosDispatchSnapshot, String?>,
    private val clearSafetyPrefs: suspend () -> Unit,
    private val deleteStaleEmail: suspend (String) -> Unit,
    private val currentSessionUserId: () -> String?,
    private val currentDataOwner: suspend () -> String?,
    sessionTokens: Flow<SessionTokens?>,
    private val sideEffects: SideEffects,
    private val nowMs: () -> Long,
    workerDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val smsFailover: SmsFailover = SmsFailover.None,
    private val fetchEmailOutcome: suspend (String) -> SosEmailDelivery? = { null },
) {
    /** Re-sends a contact's SOS SMS on the other SIM after the radio reported the first SIM unusable. */
    internal interface SmsFailover {
        fun alternateSubId(failedSubId: Int): Int?
        fun resend(
            eventId: String,
            phone: String,
            text: String,
            attempt: Int,
            subId: Int,
            onParts: (Int) -> Unit,
        ): SmsLaunchResult

        object None : SmsFailover {
            override fun alternateSubId(failedSubId: Int): Int? = null
            override fun resend(
                eventId: String,
                phone: String,
                text: String,
                attempt: Int,
                subId: Int,
                onParts: (Int) -> Unit,
            ): SmsLaunchResult = SmsLaunchResult(SmsLaunch.ERROR)
        }
    }

    internal interface SideEffects {
        fun startAlarm()
        fun stopAlarm()
        fun postNotification(event: SosEvent?)
        fun updateNotificationIfActive(event: SosEvent) = Unit
        fun acquireWakeLock()
        fun releaseWakeLock()
        fun stopFallDetection()
    }

    @Inject
    constructor(
        @ApplicationContext context: Context,
        store: SosEventStore,
        dispatcher: SosDispatcher,
        safetyPreferences: SafetyPreferences,
        outboxRepository: OutboxRepository,
        tokenStore: TokenStore,
        appPreferences: AppPreferencesRepository,
        smsSender: SmsSender,
        sosApi: SosApi,
        json: Json,
    ) : this(
        store = store,
        dispatchEvent = { eventId -> dispatcher.dispatch(eventId) },
        readSnapshotAndOwner = {
            val local = safetyPreferences.current()
            val contacts = SosDispatcher.offlineContacts(safetyPreferences.cachedContacts(), local)
            val userName = safetyPreferences.cachedUserName().ifBlank { local.cardFullName }
            val snapshot = SosDispatchSnapshot(
                contacts = contacts,
                userName = userName,
                shareUrl = local.shareUrl,
            )
            val owner = OutboxRetention.ownerOf(tokenStore.current()?.userId, appPreferences.localDataOwner())
            snapshot to owner
        },
        clearSafetyPrefs = { safetyPreferences.clearUserData() },
        deleteStaleEmail = { staleId -> outboxRepository.deleteSosEmailForEvent(staleId) },
        currentSessionUserId = { tokenStore.current()?.userId },
        currentDataOwner = { appPreferences.localDataOwner() },
        sessionTokens = tokenStore.tokens,
        sideEffects = AndroidSideEffects(context),
        nowMs = System::currentTimeMillis,
        smsFailover = object : SmsFailover {
            override fun alternateSubId(failedSubId: Int): Int? = smsSender.alternateSubscriptionId(failedSubId)

            override fun resend(
                eventId: String,
                phone: String,
                text: String,
                attempt: Int,
                subId: Int,
                onParts: (Int) -> Unit,
            ): SmsLaunchResult = smsSender.send(eventId, phone, text, onParts, attempt = attempt, onlySubId = subId)
        },
        fetchEmailOutcome = { eventId ->
            when (val result = apiCall(json) { sosApi.getSosDelivery(eventId).data }) {
                is ApiResult.Success -> sosEmailOutcomeOf(result.data.state)
                is ApiResult.Failure -> null
            }
        },
    )

    private val scope = CoroutineScope(SupervisorJob() + workerDispatcher)
    private val lock = Any()
    private var countdownJob: Job? = null
    private var countdownEventId: String? = null
    private var dispatchJob: Job? = null
    private var dispatchEventId: String? = null
    private var pendingEmailDeleteJob: Job? = null

    val event: StateFlow<SosEvent?> = store.event

    init {
        scope.launch {
            sessionTokens
                .map { it?.userId }
                .distinctUntilChanged()
                .collect { newUserId ->
                    if (newUserId != null) {
                        clearForeignEvent(newUserId)
                    }
                }
        }
        scope.launch {
            store.event
                .map { event -> event?.takeIf { it.awaitsEmailOutcome() }?.id }
                .distinctUntilChanged()
                .collectLatest { eventId -> if (eventId != null) followEmailDelivery(eventId) }
        }
    }

    private fun SosEvent.awaitsEmailOutcome(): Boolean =
        emailDelivery == SosEmailDelivery.QUEUED && nowMs() - armedAtMs < EMAIL_OUTCOME_KEPT_MS

    /**
     * The server answers "accepted" before it sends anything, so ask it what really happened. Bounded: without an
     * answer the event keeps saying that the email is not confirmed.
     */
    private suspend fun followEmailDelivery(eventId: String) {
        repeat(EMAIL_OUTCOME_CHECKS) {
            delay(EMAIL_OUTCOME_INTERVAL_MS)
            val outcome = fetchEmailOutcome(eventId) ?: return@repeat
            val updated = store.update { SosEvents.recordEmailDelivery(it, eventId, outcome) }
            if (updated?.id == eventId && updated.phase == SosPhase.DONE) {
                sideEffects.updateNotificationIfActive(updated)
            }
            return
        }
    }

    /** Starts a new SOS, or returns the one already in progress. */
    fun arm(trigger: SosTrigger): SosEvent {
        val now = nowMs()
        val sessionUser = currentSessionUserId()
        var staleDispatchedId: String? = null
        var postponedClear: SosEvent? = null
        val event = checkNotNull(
            store.update { prev ->
                val dropped = SosEvents.dropStale(prev, now)
                if (prev?.phase == SosPhase.DISPATCHING && dropped?.phase == SosPhase.DONE) {
                    staleDispatchedId = prev.id
                    if (prev.clearAfterDispatch) postponedClear = prev
                }
                SosEvents.arm(dropped, UUID.randomUUID().toString(), trigger, now, ownerUserId = sessionUser)
            },
        )
        staleDispatchedId?.let { scheduleStaleEmailDelete(it) }
        postponedClear?.let { stale -> scope.launch { runPostponedClear(stale) } }
        resume(event)
        return event
    }

    /** Re-attaches timers and dispatch to a persisted active event, e.g. after the process was recreated. */
    fun restore(): SosEvent? {
        val now = nowMs()
        val sessionUser = currentSessionUserId()
        var staleDispatchedId: String? = null
        var clearedForeign = false
        var postponedClear: SosEvent? = null
        val current = store.update { prev ->
            if (prev != null && sessionUser != null && prev.ownedByOtherThan(sessionUser)) {
                clearedForeign = true
                if (prev.phase == SosPhase.DISPATCHING) {
                    staleDispatchedId = prev.id
                }
                null
            } else {
                val dropped = SosEvents.dropStale(prev, now)
                if (prev?.phase == SosPhase.DISPATCHING && dropped?.phase == SosPhase.DONE) {
                    staleDispatchedId = prev.id
                    if (prev.clearAfterDispatch) postponedClear = prev
                }
                // A stale event whose owner signed out keeps that owner's contacts in its snapshot; drop it.
                if (postponedClear != null) null else dropped
            }
        }
        staleDispatchedId?.let { scheduleStaleEmailDelete(it) }
        postponedClear?.let { stale -> scope.launch { runPostponedClear(stale) } }
        if (clearedForeign) {
            sideEffects.postNotification(null)
            return null
        }
        if (current != null && current.isActive) resume(current)
        if (current?.phase == SosPhase.CANCELLED || staleDispatchedId != null) {
            sideEffects.postNotification(current)
        }
        return current
    }

    fun cancel(eventId: String) {
        val event = store.update { SosEvents.cancel(it, eventId, nowMs()) }
        if (event == null || event.id != eventId || event.phase != SosPhase.CANCELLED) return
        synchronized(lock) {
            if (countdownEventId == eventId) {
                countdownJob?.cancel()
                countdownJob = null
                countdownEventId = null
            }
        }
        finishSideEffects(event)
    }

    fun sendNow(eventId: String) {
        beginDispatch(eventId)
    }

    /**
     * Records a per-part SMS report. A send failure meaning the SIM could not reach the network (no service,
     * radio off, generic failure) triggers exactly one retry of that contact on the other active SIM, which
     * rescues Dual-SIM phones whose default SIM is a data-only eSIM.
     */
    fun recordSmsPart(
        eventId: String,
        phoneKey: String,
        part: Int,
        outcome: SmsPartOutcome,
        attempt: Int = 0,
        usedSubId: Int = NO_SUBSCRIPTION,
        resultCode: Int = RESULT_UNKNOWN,
    ) {
        val before = store.event.value
        val updated = store.update { SosEvents.recordSmsPart(it, eventId, phoneKey, part, outcome, attempt) }
        if (updated != null && updated != before && updated.id == eventId && updated.phase == SosPhase.DONE) {
            sideEffects.updateNotificationIfActive(updated)
        }
        if (outcome == SmsPartOutcome.SEND_FAILED && SmsSender.isFailoverResultCode(resultCode)) {
            retryOnAlternateSim(eventId, phoneKey, attempt, usedSubId)
        }
    }

    private fun retryOnAlternateSim(eventId: String, phoneKey: String, failedAttempt: Int, failedSubId: Int) {
        if (failedAttempt >= SosEvents.MAX_SMS_FAILOVERS) return
        val alternate = smsFailover.alternateSubId(failedSubId) ?: return
        var started = false
        val event = store.update { prev ->
            val next = SosEvents.beginSmsFailover(prev, eventId, phoneKey, failedAttempt)
            started = next !== prev
            next
        }
        if (!started || event == null) return
        val row = event.contacts.firstOrNull { it.phoneKey == phoneKey } ?: return
        val retryAttempt = failedAttempt + 1
        Log.i(TAG, "SOS SMS failed on subscription $failedSubId; retrying once on $alternate")
        val result = try {
            smsFailover.resend(eventId, row.phone, SosDispatcher.smsTextFor(event), retryAttempt, alternate) { parts ->
                store.update { SosEvents.recordPartCount(it, eventId, phoneKey, parts) }
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "SOS SMS retry on the other SIM failed", e)
            SmsLaunchResult(SmsLaunch.ERROR)
        }
        val recorded = store.update { SosEvents.recordLaunch(it, eventId, phoneKey, result.launch, result.partCount) }
        if (recorded != null && recorded.id == eventId && recorded.phase == SosPhase.DONE) {
            sideEffects.updateNotificationIfActive(recorded)
        }
    }

    /**
     * Called when the session ends (sign-out or refresh failure). Fall detection stops so the sensor service
     * does not keep running for a signed-out user, unless an SOS is counting down or dispatching: cutting the
     * foreground service then could kill the alert. Safety preferences are kept so detection resumes on the
     * next sign-in.
     */
    fun onSessionEnded() {
        if (store.event.value?.isActive == true) return
        sideEffects.stopFallDetection()
    }

    /**
     * Clears everything tied to the signed-in user. If an SOS dispatch is actively running and fresh,
     * snapshots its contacts/card data into the event and defers clearing until dispatch finishes.
     * When another account is signing in ([accountSwitch]), nothing is deferred: the previous account's
     * dispatch is stopped and its data cleared before the new session starts.
     */
    suspend fun clearUserData(accountSwitch: Boolean = false) {
        val now = nowMs()
        val existing = store.event.value
        if (existing?.phase == SosPhase.COUNTDOWN) {
            cancel(existing.id)
        }
        val active = store.event.value
        if (active != null && active.phase == SosPhase.DISPATCHING) {
            val dropped = SosEvents.dropStale(active, now)
            if (!accountSwitch && dropped?.phase == SosPhase.DISPATCHING && !active.clearAfterDispatch) {
                if (active.dispatchSnapshot == null) {
                    val (snapshot, ownerId) = readSnapshotAndOwner()
                    store.update { SosEvents.withSnapshot(it, active.id, snapshot, ownerId) }
                }
                val flagged = store.update { SosEvents.markClearAfterDispatch(it, active.id) }
                if (flagged?.id == active.id && flagged.phase == SosPhase.DISPATCHING && flagged.clearAfterDispatch) {
                    return
                }
            }
            if (dropped?.phase == SosPhase.DONE) {
                deleteStaleEmail(active.id)
            }
        }
        synchronized(lock) {
            countdownJob?.cancel()
            countdownJob = null
            countdownEventId = null
            dispatchJob?.cancel()
            dispatchJob = null
            dispatchEventId = null
        }
        store.clear()
        sideEffects.stopAlarm()
        sideEffects.releaseWakeLock()
        sideEffects.postNotification(null)
        sideEffects.stopFallDetection()
        clearSafetyPrefs()
    }

    private fun clearForeignEvent(signedInUserId: String) {
        var staleDispatchId: String? = null
        val previous = store.event.value
        val updated = store.update { prev ->
            if (prev != null && prev.ownedByOtherThan(signedInUserId)) {
                if (prev.phase == SosPhase.DISPATCHING) {
                    staleDispatchId = prev.id
                }
                null
            } else {
                prev
            }
        }
        if (previous != null && updated == null && previous.ownedByOtherThan(signedInUserId)) {
            synchronized(lock) {
                if (countdownEventId == previous.id) {
                    countdownJob?.cancel()
                    countdownJob = null
                    countdownEventId = null
                }
                if (dispatchEventId == previous.id) {
                    dispatchJob?.cancel()
                    dispatchJob = null
                    dispatchEventId = null
                }
            }
            staleDispatchId?.let { scheduleStaleEmailDelete(it) }
            sideEffects.stopAlarm()
            sideEffects.releaseWakeLock()
            sideEffects.postNotification(null)
        }
    }

    private fun scheduleStaleEmailDelete(staleId: String) {
        synchronized(lock) {
            val prev = pendingEmailDeleteJob
            pendingEmailDeleteJob = scope.launch {
                prev?.join()
                deleteStaleEmail(staleId)
            }
        }
    }

    private fun resume(event: SosEvent) {
        when (event.phase) {
            SosPhase.COUNTDOWN -> startCountdown(event)
            SosPhase.DISPATCHING -> startDispatch(event)
            SosPhase.DONE, SosPhase.CANCELLED -> Unit
        }
    }

    private fun startCountdown(event: SosEvent) {
        synchronized(lock) {
            if (countdownEventId == event.id && countdownJob?.isActive == true) return
            sideEffects.acquireWakeLock()
            sideEffects.startAlarm()
            sideEffects.postNotification(event)
            countdownEventId = event.id
            countdownJob = scope.launch {
                delay((event.deadlineMs - nowMs()).coerceAtLeast(0L))
                beginDispatch(event.id)
            }
        }
    }

    private fun beginDispatch(eventId: String) {
        val event = store.update { SosEvents.beginDispatch(it, eventId, nowMs()) }
        if (event == null || event.id != eventId || event.phase != SosPhase.DISPATCHING) return
        startDispatch(event)
    }

    private fun startDispatch(event: SosEvent) {
        synchronized(lock) {
            if (dispatchEventId == event.id && dispatchJob?.isActive == true) return
            if (countdownEventId == event.id) {
                countdownJob?.cancel()
                countdownJob = null
                countdownEventId = null
            }
            sideEffects.stopAlarm()
            sideEffects.acquireWakeLock()
            sideEffects.postNotification(event)
            dispatchEventId = event.id
            dispatchJob = scope.launch {
                try {
                    val deleteJob = synchronized(lock) { pendingEmailDeleteJob }
                    deleteJob?.join()
                    val current = store.event.value
                    if (current?.id == event.id && current.phase == SosPhase.DISPATCHING && current.dispatchSnapshot == null) {
                        val (snapshot, ownerId) = readSnapshotAndOwner()
                        store.update { SosEvents.withSnapshot(it, event.id, snapshot, ownerId) }
                    }
                    dispatchEvent(event.id)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "SOS dispatch failed for ${event.id}", e)
                } finally {
                    withContext(NonCancellable) {
                        val done = store.update { SosEvents.complete(it, event.id, nowMs()) }
                        val finished = done?.takeIf { it.id == event.id }
                        if (finished?.clearAfterDispatch == true) {
                            store.update { if (it?.id == event.id) null else it }
                            runPostponedClear(finished)
                            sideEffects.stopAlarm()
                            sideEffects.postNotification(null)
                            sideEffects.releaseWakeLock()
                        } else {
                            finishSideEffects(finished)
                        }
                    }
                }
            }
        }
    }

    /**
     * Runs the sign-out cleanup [clearUserData] postponed for [event], unless another account's data is on the
     * phone by now (that account's sign-in already cleared the previous one's).
     */
    private suspend fun runPostponedClear(event: SosEvent) {
        val sessionUser = currentSessionUserId()
        val dataOwner = currentDataOwner()
        val safeToClear = (sessionUser == null || sessionUser == event.ownerUserId) &&
            (dataOwner == null || dataOwner == event.ownerUserId)
        if (safeToClear) {
            sideEffects.stopFallDetection()
            clearSafetyPrefs()
        }
    }

    /** An event armed while signed out has no owner yet and belongs to whoever signs in next. */
    private fun SosEvent.ownedByOtherThan(userId: String): Boolean = ownerUserId != null && ownerUserId != userId

    private fun finishSideEffects(event: SosEvent?) {
        sideEffects.stopAlarm()
        if (event != null) sideEffects.postNotification(event)
        sideEffects.releaseWakeLock()
    }

    private class AndroidSideEffects(private val context: Context) : SideEffects {
        private val alarm = SosAlarm(context)
        private val lock = Any()
        private var wakeLock: PowerManager.WakeLock? = null

        override fun startAlarm() = alarm.start()

        override fun stopAlarm() = alarm.stop()

        override fun postNotification(event: SosEvent?) {
            SosNotifications.post(context, event)
        }

        override fun updateNotificationIfActive(event: SosEvent) {
            SosNotifications.updateIfActive(context, event)
        }

        override fun acquireWakeLock() {
            synchronized(lock) {
                val existing = wakeLock
                if (existing != null && existing.isHeld) return
                val pm = context.getSystemService(PowerManager::class.java) ?: return
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG).apply {
                    setReferenceCounted(false)
                    acquire(WAKE_LOCK_TIMEOUT_MS)
                }
            }
        }

        override fun releaseWakeLock() {
            synchronized(lock) {
                wakeLock?.takeIf { it.isHeld }?.release()
                wakeLock = null
            }
        }

        override fun stopFallDetection() {
            FallDetectionService.stop(context)
        }
    }

    private companion object {
        const val TAG = "SosController"
        const val NO_SUBSCRIPTION = -1

        /** Not one of the SmsManager result codes, so tests and callers without a code never trigger a retry. */
        const val RESULT_UNKNOWN = Int.MIN_VALUE
        const val WAKE_LOCK_TAG = "healthos:sos"
        const val WAKE_LOCK_TIMEOUT_MS = 10 * 60_000L

        /** Together two minutes: the server retries a failing mail server for up to about a minute per contact. */
        const val EMAIL_OUTCOME_INTERVAL_MS = 3_000L
        const val EMAIL_OUTCOME_CHECKS = 40

        /** The server forgets an outcome after a day. */
        const val EMAIL_OUTCOME_KEPT_MS = 24 * 60 * 60_000L
    }
}

/** Looping alarm sound and vibration played during the countdown, regardless of which screen is visible. */
private class SosAlarm(private val context: Context) {
    private var ringtone: Ringtone? = null
    private var vibrator: Vibrator? = null

    @Synchronized
    fun start() {
        if (ringtone != null || vibrator != null) return
        try {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            ringtone = RingtoneManager.getRingtone(context, uri)?.apply {
                audioAttributes = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                isLooping = true
                play()
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "SOS alarm sound unavailable", e)
        }
        try {
            val v = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                context.getSystemService(VibratorManager::class.java)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Vibrator::class.java)
            }
            val effect = VibrationEffect.createWaveform(longArrayOf(0, 500, 300), 0)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                v?.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM))
            } else {
                @Suppress("DEPRECATION")
                v?.vibrate(
                    effect,
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build(),
                )
            }
            vibrator = v
        } catch (e: RuntimeException) {
            Log.w(TAG, "SOS vibration unavailable", e)
        }
    }

    @Synchronized
    fun stop() {
        runCatching { ringtone?.stop() }
        ringtone = null
        runCatching { vibrator?.cancel() }
        vibrator = null
    }

    private companion object {
        const val TAG = "SosAlarm"
    }
}
