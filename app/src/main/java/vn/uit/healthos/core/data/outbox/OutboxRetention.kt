package vn.uit.healthos.core.data.outbox

import vn.uit.healthos.feature.safety.OUTBOX_TYPE_SOS_EMAIL

/**
 * Which queued writes outlive the session that queued them, and who owns them.
 *
 * An SOS email is a safety alert, not account data: signing out, or the session expiring while the phone is
 * offline, must not silently cancel it. Such items stay queued when the account's local data is wiped and are sent
 * as soon as the same account is signed in again ([OutboxEntity.ownerUserId] keeps them from going out under another
 * account). Every other type is wiped with the rest of the account's data on sign-out.
 */
object OutboxRetention {
    val SESSION_INDEPENDENT_TYPES: List<String> = listOf(OUTBOX_TYPE_SOS_EMAIL)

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
