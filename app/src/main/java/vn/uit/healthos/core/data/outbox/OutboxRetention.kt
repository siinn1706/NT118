package vn.uit.healthos.core.data.outbox

import vn.uit.healthos.feature.safety.OUTBOX_TYPE_SOS_EMAIL
import java.util.concurrent.TimeUnit

/**
 * Which queued writes outlive the session that queued them, and how long a queued write stays worth sending.
 *
 * An SOS email is a safety alert, not account data: signing out, or the session expiring while the phone is
 * offline, must not silently cancel it. Such items stay queued when the account's local data is wiped and are sent
 * as soon as the same account is signed in again ([OutboxEntity.ownerUserId] keeps them from going out under another
 * account, and a different account signing in drops them). Every other type is wiped with the rest of the account's
 * data on sign-out.
 *
 * An alert is only useful while it is current: an SOS email older than [SOS_MAX_AGE_MILLIS] is dropped instead of
 * telling the contacts about an emergency that is long over.
 */
object OutboxRetention {
    val SESSION_INDEPENDENT_TYPES: List<String> = listOf(OUTBOX_TYPE_SOS_EMAIL)

    val SOS_MAX_AGE_MILLIS: Long = TimeUnit.HOURS.toMillis(24)

    private val MAX_AGE_MILLIS: Map<String, Long> = mapOf(OUTBOX_TYPE_SOS_EMAIL to SOS_MAX_AGE_MILLIS)

    /** How long after being queued an item of [type] may still be sent; null when it never expires. */
    fun maxAgeMillis(type: String): Long? = MAX_AGE_MILLIS[type]
}
