package vn.uit.healthos.core.data.outbox

import vn.uit.healthos.feature.friends.OUTBOX_TYPE_DM_SEND
import vn.uit.healthos.feature.safety.OUTBOX_TYPE_SOS_EMAIL

/**
 * Which queued writes outlive the session that queued them, how long they stay valid, and who owns them.
 *
 * An SOS email is a safety alert, not account data: signing out, or the session expiring while the phone is
 * offline, must not silently cancel it. Such items stay queued when the account's local data is wiped and are sent
 * as soon as the same account is signed in again ([OutboxEntity.ownerUserId] keeps them from going out under another
 * account), up to [SOS_EMAIL_TTL_MS] (24 hours) after which a stale alert is dropped. Every other type is wiped with
 * the rest of the account's data on sign-out.
 */
object OutboxRetention {
    const val SOS_EMAIL_TTL_MS: Long = 24 * 60 * 60_000L

    /**
     * Offline and rate-limited sends never spend an attempt, so without an age limit a direct message could show
     * "sending" forever. After a day it is dropped and marked failed, and the user can resend it.
     */
    const val DM_SEND_TTL_MS: Long = 24 * 60 * 60_000L

    val SESSION_INDEPENDENT_TYPES: List<String> = listOf(OUTBOX_TYPE_SOS_EMAIL)

    /** Maximum age before an item of [type] is too stale to send, or null if it has no TTL. */
    fun maxAgeMs(type: String): Long? = when (type) {
        OUTBOX_TYPE_SOS_EMAIL -> SOS_EMAIL_TTL_MS
        OUTBOX_TYPE_DM_SEND -> DM_SEND_TTL_MS
        else -> null
    }

    /** True once [createdAtMs] has reached [maxAgeMs] relative to [nowMs]; backwards clock jumps stay valid. */
    fun isExpired(type: String, createdAtMs: Long, nowMs: Long): Boolean {
        val ttl = maxAgeMs(type) ?: return false
        return nowMs - createdAtMs >= ttl
    }

    /**
     * The owner stamped on a new item: the signed-in account or, while the session is missing (expired, or signed
     * out with fall detection still armed), the last account whose data is on the phone. An SOS raised in that gap
     * belongs to that person and must never go out under whoever signs in next.
     */
    fun ownerOf(sessionUserId: String?, localDataOwner: String?): String? = sessionUserId ?: localDataOwner

    /**
     * Whether kept items that [userId] does not own are deleted when [userId] signs in. They are dropped whenever
     * the account differs from the one the phone's data belongs to: sending them would email the new account's
     * contacts about someone else, and holding them would deliver a stale alert if the old owner ever came back.
     */
    fun dropsUnownedKeptItems(previousOwner: String?, userId: String): Boolean = previousOwner != userId
}
