package vn.uit.healthos.feature.safety

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import vn.uit.healthos.core.data.outbox.OutboxFlusher
import vn.uit.healthos.core.data.outbox.OutboxRepository
import vn.uit.healthos.core.data.outbox.OutboxRetention
import vn.uit.healthos.core.data.outbox.OutboxRunResult
import vn.uit.healthos.core.data.session.AppPreferencesRepository
import vn.uit.healthos.core.data.session.TokenStore
import vn.uit.healthos.core.network.ApiResult
import vn.uit.healthos.feature.profile.EmergencyContactDto
import vn.uit.healthos.feature.profile.UserProfileDto
import vn.uit.healthos.feature.profile.ProfileRepository
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Runs the dispatch steps of a [SosPhase.DISPATCHING] event. Each step records its result on the persisted
 * event and is skipped when already recorded, so resuming after process death never repeats completed work.
 *
 * Order: location (bounded), SMS to snapshotted contacts, email enqueued in the outbox, network refresh of
 * `GET /users/me` (same owner only), and an immediate bounded flush of the SOS email queue.
 */
@Singleton
class SosDispatcher internal constructor(
    private val store: SosEventStorage,
    private val getBestLocation: suspend (Long) -> SosLocation?,
    private val sendSmsWithRadio: (String, String, String, (Int) -> Unit) -> SmsLaunchResult,
    private val getProfile: suspend () -> ApiResult<UserProfileDto>,
    private val readSnapshotAndOwner: suspend () -> Pair<SosDispatchSnapshot, String?>,
    private val saveProfileCache: suspend (String?, List<EmergencyContactDto>) -> Unit,
    private val enqueueSosEmail: suspend (SosEmailRequestBody, String) -> Unit,
    private val flushSosEmail: suspend () -> OutboxRunResult,
    private val currentSessionUserId: () -> String?,
) {
    @Inject
    constructor(
        store: SosEventStore,
        locationProvider: LocationProvider,
        smsSender: SmsSender,
        profileRepository: ProfileRepository,
        safetyPreferences: SafetyPreferences,
        outboxRepository: OutboxRepository,
        outboxFlusher: OutboxFlusher,
        tokenStore: TokenStore,
        appPreferences: AppPreferencesRepository,
    ) : this(
        store = store,
        getBestLocation = { timeoutMs -> locationProvider.getBestLocation(timeoutMs = timeoutMs) },
        sendSmsWithRadio = { eventId, phone, text, onParts -> smsSender.send(eventId, phone, text, onParts) },
        getProfile = { profileRepository.getProfile() },
        readSnapshotAndOwner = {
            val local = safetyPreferences.current()
            val contacts = offlineContacts(safetyPreferences.cachedContacts(), local)
            val userName = safetyPreferences.cachedUserName().ifBlank { local.cardFullName }
            val snapshot = SosDispatchSnapshot(
                contacts = contacts,
                userName = userName,
                shareUrl = local.shareUrl,
            )
            val owner = OutboxRetention.ownerOf(tokenStore.current()?.userId, appPreferences.localDataOwner())
            snapshot to owner
        },
        saveProfileCache = { name, contacts -> safetyPreferences.saveProfileCache(name, contacts) },
        enqueueSosEmail = { body, dedupeKey ->
            outboxRepository.enqueue(
                type = OUTBOX_TYPE_SOS_EMAIL,
                payload = body,
                serializer = SosEmailRequestBody.serializer(),
                dedupeKey = dedupeKey,
            )
        },
        flushSosEmail = { outboxFlusher.flush(OUTBOX_TYPE_SOS_EMAIL) },
        currentSessionUserId = { tokenStore.current()?.userId },
    )

    suspend fun dispatch(eventId: String) {
        var event = activeEvent(eventId) ?: return
        if (!matchesCurrentSessionOwner(event)) return

        if (event.dispatchSnapshot == null) {
            val (snapshot, ownerId) = readSnapshotAndOwner()
            event = store.update { SosEvents.withSnapshot(it, eventId, snapshot, ownerId) }
                .takeIfActive(eventId) ?: return
            if (!matchesCurrentSessionOwner(event)) return
        }

        if (!event.locationResolved) {
            val location = getBestLocation(LOCATION_TIMEOUT_MS)
            event = store.update { SosEvents.withLocation(it, eventId, location) }
                .takeIfActive(eventId) ?: return
            if (!matchesCurrentSessionOwner(event)) return
        }

        val snapshot = event.dispatchSnapshot ?: SosDispatchSnapshot()
        val smsText = smsTextFor(event)

        sendSms(eventId, snapshot.contacts, smsText)

        if (!matchesCurrentSessionOwner(event)) return

        if (!event.emailQueued) {
            enqueueSosEmail(
                SosEmailRequestBody(
                    trigger = event.trigger.apiValue,
                    lat = event.location?.lat,
                    lng = event.location?.lng,
                    accuracyM = event.location?.accuracyM,
                    occurredAt = Instant.ofEpochMilli(event.armedAtMs).toString(),
                    clientEventId = event.id,
                    cardUrl = snapshot.shareUrl,
                ),
                "$OUTBOX_TYPE_SOS_EMAIL:${event.id}",
            )
            event = store.update { SosEvents.markEmailQueued(it, eventId) }
                .takeIfActive(eventId) ?: return
        }

        if (!event.contactsRefreshed && isSameSignedInOwner(event)) {
            val profile = (getProfile() as? ApiResult.Success)?.data
            if (profile != null && isSameSignedInOwner(event)) {
                val contacts = profile.emergencyContacts.orEmpty()
                saveProfileCache(profile.fullName ?: profile.displayName, contacts)
                sendSms(eventId, contacts, smsText)
                store.update { SosEvents.markContactsRefreshed(it, eventId) }
            }
        }

        try {
            withTimeoutOrNull(IMMEDIATE_FLUSH_TIMEOUT_MS) {
                flushSosEmail()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Immediate SOS email flush failed; worker stays fallback", e)
        }
    }

    /** Adds rows for new contacts, then sends every row not yet handed to the radio. */
    private fun sendSms(eventId: String, contacts: List<EmergencyContactDto>, text: String) {
        val event = store.update { SosEvents.addContacts(it, eventId, contacts) }
            .takeIfActive(eventId) ?: return
        event.contacts
            .filter { it.sms.launch == SmsLaunch.PENDING }
            .forEach { row ->
                val result = sendSmsWithRadio(eventId, row.phone, text) { partCount ->
                    store.update { SosEvents.recordPartCount(it, eventId, row.phoneKey, partCount) }
                }
                store.update { SosEvents.recordLaunch(it, eventId, row.phoneKey, result.launch, result.partCount) }
            }
    }

    private fun matchesCurrentSessionOwner(event: SosEvent): Boolean {
        val sessionUser = currentSessionUserId() ?: return true
        return event.ownerUserId == null || event.ownerUserId == sessionUser
    }

    private fun isSameSignedInOwner(event: SosEvent): Boolean {
        val sessionUser = currentSessionUserId() ?: return false
        return event.ownerUserId == sessionUser
    }

    private fun activeEvent(eventId: String): SosEvent? = store.event.value.takeIfActive(eventId)

    private fun SosEvent?.takeIfActive(eventId: String): SosEvent? =
        this?.takeIf { it.id == eventId && it.phase == SosPhase.DISPATCHING }

    internal companion object {
        const val TAG = "SosDispatcher"
        const val LOCATION_TIMEOUT_MS = 10_000L
        const val IMMEDIATE_FLUSH_TIMEOUT_MS = 10_000L

        /** The SOS SMS body for [event]; also used to resend the same text on the other SIM. */
        fun smsTextFor(event: SosEvent): String {
            val snapshot = event.dispatchSnapshot ?: SosDispatchSnapshot()
            return SosSmsFormatter.formatMessage(
                userName = snapshot.userName,
                trigger = event.trigger.apiValue,
                occurredAt = Instant.ofEpochMilli(event.armedAtMs),
                location = event.location,
                cardUrl = snapshot.shareUrl,
            )
        }

        /** Cached profile contacts; before any profile was cached, the emergency card's primary contact. */
        fun offlineContacts(
            cached: List<EmergencyContactDto>,
            local: SafetyLocalState,
        ): List<EmergencyContactDto> {
            if (cached.isNotEmpty() || local.cardPrimaryContactPhone.isBlank()) return cached
            return listOf(
                EmergencyContactDto(
                    name = local.cardPrimaryContactName.ifBlank { local.cardPrimaryContactPhone },
                    phone = local.cardPrimaryContactPhone,
                    relationship = "",
                ),
            )
        }
    }
}
