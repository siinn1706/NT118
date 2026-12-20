package vn.uit.healthos.feature.safety

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.util.Log
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import javax.inject.Singleton

/** Pure Vietnamese SOS SMS formatter and the UCS-2 splitter used when the platform splitter is refused. */
object SosSmsFormatter {
    /** A UCS-2 SMS holds 70 characters alone, or 67 per part once a multipart header is added. */
    const val UCS2_SINGLE_LIMIT = 70
    const val UCS2_PART_LIMIT = 67

    /**
     * Splits [message] into UCS-2 sized parts, never between the two halves of a surrogate pair.
     * UCS-2 sizing is valid for any text, so the parts are never too long for the radio.
     */
    fun splitUcs2(message: String): ArrayList<String> {
        if (message.length <= UCS2_SINGLE_LIMIT) return arrayListOf(message)
        val parts = ArrayList<String>()
        var start = 0
        while (start < message.length) {
            var end = minOf(start + UCS2_PART_LIMIT, message.length)
            if (end < message.length && Character.isHighSurrogate(message[end - 1])) end--
            parts += message.substring(start, end)
            start = end
        }
        return parts
    }

    fun formatMessage(
        userName: String,
        trigger: String,
        occurredAt: Instant,
        location: SosLocation?,
        cardUrl: String?,
        zone: ZoneId = ZoneId.systemDefault(),
    ): String {
        val time = occurredAt.atZone(zone).format(DateTimeFormatter.ofPattern("HH:mm dd/MM"))
        val reason = if (trigger == SosTrigger.FALL.apiValue) "phát hiện té ngã" else "kích hoạt SOS khẩn cấp"
        val sb = StringBuilder()
        sb.append("[SOS HealthOS] ").append(userName.ifBlank { "Người dùng" })
            .append(" ").append(reason).append(" lúc ").append(time).append(".")
        if (location != null) {
            val fixTimeMs = location.fixTimeMs
            if (fixTimeMs != null && LocationFreshness.shouldLabelTime(occurredAt.toEpochMilli(), fixTimeMs)) {
                val fixLabel = Instant.ofEpochMilli(fixTimeMs).atZone(zone)
                    .format(DateTimeFormatter.ofPattern("HH:mm"))
                sb.append(" Vị trí (lúc ").append(fixLabel).append("): ").append(location.mapsUrl())
            } else {
                sb.append(" Vị trí: ").append(location.mapsUrl())
            }
        }
        if (!cardUrl.isNullOrBlank()) {
            sb.append(" Thẻ y tế: ").append(cardUrl)
        }
        return sb.toString()
    }
}

/** Outcome of handing an SOS SMS to the radio; [subId] is the subscription that accepted it, when known. */
data class SmsLaunchResult(
    val launch: SmsLaunch,
    val partCount: Int = 0,
    val subId: Int = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
)

/**
 * Hands an SOS SMS to the radio. Each part carries explicit sent/delivered PendingIntents addressed to
 * [SosEventReceiver], which records the real per-part outcome on the SOS event.
 *
 * On Dual-SIM phones the voice/SMS SIM is preferred over a data-only eSIM; if the radio rejects the hand-off
 * synchronously the next active SIM is tried, and [SosController] retries once on the other SIM when the
 * radio later reports a no-service / radio-off / generic failure.
 */
@Singleton
class SmsSender @Inject constructor(
    @param:ApplicationContext private val context: Context,
) {
    fun hasPermission(): Boolean = ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.SEND_SMS,
    ) == PackageManager.PERMISSION_GRANTED

    /**
     * Sends [message] to [phone]. [attempt] tags the report intents so reports from an abandoned attempt are
     * ignored; [onlySubId] pins the subscription (used for the one-shot failover to the other SIM).
     */
    fun send(
        eventId: String,
        phone: String,
        message: String,
        onParts: (Int) -> Unit = {},
        attempt: Int = 0,
        onlySubId: Int? = null,
    ): SmsLaunchResult {
        if (!hasPermission()) return SmsLaunchResult(SmsLaunch.NO_PERMISSION)
        val cleaned = phone.trim()
        val phoneKey = SosEvents.phoneKey(cleaned)
        if (phoneKey.isEmpty()) return SmsLaunchResult(SmsLaunch.INVALID_NUMBER)
        val subIds = when {
            onlySubId != null -> listOf(onlySubId)
            else -> candidateSubscriptionIds().ifEmpty { listOf(SubscriptionManager.INVALID_SUBSCRIPTION_ID) }
        }
        for (subId in subIds) {
            try {
                return sendOnSubscription(subId, eventId, cleaned, phoneKey, message, attempt, onParts)
                    ?: continue
            } catch (e: SecurityException) {
                Log.w(TAG, "SMS permission rejected by telephony", e)
                return SmsLaunchResult(SmsLaunch.NO_PERMISSION)
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "SMS rejected for invalid destination", e)
                return SmsLaunchResult(SmsLaunch.INVALID_NUMBER)
            } catch (e: RuntimeException) {
                Log.w(TAG, "SMS could not be handed to the radio on subscription $subId", e)
            }
        }
        return SmsLaunchResult(SmsLaunch.ERROR)
    }

    /** The other active SIM to retry on after [failedSubId] reported a send failure, if there is one. */
    fun alternateSubscriptionId(failedSubId: Int): Int? =
        alternateSubscriptionId(candidateSubscriptionIds(), failedSubId)

    /** Returns null when no SmsManager exists for [subId], so the caller moves on to the next SIM. */
    private fun sendOnSubscription(
        subId: Int,
        eventId: String,
        destination: String,
        phoneKey: String,
        message: String,
        attempt: Int,
        onParts: (Int) -> Unit,
    ): SmsLaunchResult? {
        val manager = smsManager(subId) ?: return null
        val parts = divideForSending(manager, message)
        if (parts.isEmpty()) return SmsLaunchResult(SmsLaunch.ERROR)
        val sent = ArrayList<PendingIntent>(parts.size)
        val delivered = ArrayList<PendingIntent>(parts.size)
        parts.indices.forEach { part ->
            sent += SosEventReceiver.smsReportIntent(
                context,
                SosEventReceiver.ACTION_SMS_SENT,
                eventId,
                phoneKey,
                part,
                attempt = attempt,
                subId = subId,
            )
            delivered += SosEventReceiver.smsReportIntent(
                context,
                SosEventReceiver.ACTION_SMS_DELIVERED,
                eventId,
                phoneKey,
                part,
                attempt = attempt,
                subId = subId,
            )
        }
        // Recorded before the hand-off so a fast sent report always finds the part count.
        onParts(parts.size)
        manager.sendMultipartTextMessage(destination, null, parts, sent, delivered)
        return SmsLaunchResult(SmsLaunch.QUEUED, parts.size, subId)
    }

    private fun candidateSubscriptionIds(): List<Int> = candidateSmsSubscriptionIds(
        defaultSmsSubId = SmsManager.getDefaultSmsSubscriptionId(),
        defaultVoiceSubId = SubscriptionManager.getDefaultVoiceSubscriptionId(),
        defaultDataSubId = SubscriptionManager.getDefaultDataSubscriptionId(),
        defaultSubId = SubscriptionManager.getDefaultSubscriptionId(),
        activeSubIds = activeSubscriptionIds(),
    )

    /**
     * Subscription ids of the SIM slots, read without READ_PHONE_STATE: the slot count needs API 30
     * (`activeModemCount`), the static per-slot lookup needs API 34, and older releases use the
     * per-slot list, which some OEM builds still guard, hence the defensive wrapping.
     */
    private fun activeSubscriptionIds(): List<Int> {
        val slotCount = slotCount()
        val ids = ArrayList<Int>(slotCount)
        for (slot in 0 until slotCount) {
            val id = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                runCatching { SubscriptionManager.getSubscriptionId(slot) }.getOrNull()
            } else {
                runCatching {
                    @Suppress("DEPRECATION")
                    context.getSystemService(SubscriptionManager::class.java)
                        ?.getSubscriptionIds(slot)
                        ?.firstOrNull()
                }.getOrNull()
            }
            if (id != null && id != SubscriptionManager.INVALID_SUBSCRIPTION_ID && id >= 0) ids += id
        }
        return ids
    }

    private fun slotCount(): Int {
        val telephony = context.getSystemService(TelephonyManager::class.java) ?: return DEFAULT_SLOT_COUNT
        val count = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { telephony.activeModemCount }.getOrNull()
        } else {
            null
        }
        return (count ?: DEFAULT_SLOT_COUNT).coerceIn(0, MAX_SLOT_COUNT)
    }

    private fun smsManager(subId: Int): SmsManager? {
        val hasSub = subId != SubscriptionManager.INVALID_SUBSCRIPTION_ID
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val base = context.getSystemService(SmsManager::class.java) ?: return null
            if (hasSub) base.createForSubscriptionId(subId) else base
        } else {
            @Suppress("DEPRECATION")
            if (hasSub) SmsManager.getSmsManagerForSubscriptionId(subId) else SmsManager.getDefault()
        }
    }

    internal companion object {
        const val TAG = "SmsSender"

        /** At most the primary SIM and one alternate are tried for an emergency SMS. */
        const val MAX_SMS_SUBSCRIPTIONS = 2

        /** Slots probed when the modem count cannot be read (API 29): covers single and Dual-SIM phones. */
        private const val DEFAULT_SLOT_COUNT = 2
        private const val MAX_SLOT_COUNT = 4

        /**
         * Orders the subscriptions an emergency SMS should try: the default SMS SIM, the default voice SIM, any
         * active SIM that is not the default data SIM (a data-only travel eSIM often cannot send SMS), the
         * generic default, and only then the data SIM. Invalid and duplicate ids are dropped.
         */
        fun candidateSmsSubscriptionIds(
            defaultSmsSubId: Int,
            defaultVoiceSubId: Int,
            defaultDataSubId: Int,
            defaultSubId: Int,
            activeSubIds: List<Int> = emptyList(),
            invalidSubId: Int = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
        ): List<Int> = sequence {
            yield(defaultSmsSubId)
            yield(defaultVoiceSubId)
            yieldAll(activeSubIds.filter { it != defaultDataSubId })
            yield(defaultSubId)
            yield(defaultDataSubId)
            yieldAll(activeSubIds)
        }
            .filter { it != invalidSubId && it >= 0 }
            .distinct()
            .take(MAX_SMS_SUBSCRIPTIONS)
            .toList()

        /**
         * Resolves a concrete subscription id when Dual-SIM is set to "Ask every time"
         * ([SubscriptionManager.INVALID_SUBSCRIPTION_ID]) so emergency SMS still goes out over an active SIM.
         */
        fun resolveSmsSubscriptionId(
            defaultSmsSubId: Int,
            defaultVoiceSubId: Int,
            defaultDataSubId: Int,
            defaultSubId: Int,
            activeSubIds: List<Int> = emptyList(),
            invalidSubId: Int = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
        ): Int = candidateSmsSubscriptionIds(
            defaultSmsSubId,
            defaultVoiceSubId,
            defaultDataSubId,
            defaultSubId,
            activeSubIds,
            invalidSubId,
        ).firstOrNull() ?: invalidSubId

        /** The first candidate other than [failedSubId]; none when the failed send used the platform default. */
        fun alternateSubscriptionId(
            candidates: List<Int>,
            failedSubId: Int,
            invalidSubId: Int = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
        ): Int? {
            if (failedSubId == invalidSubId || failedSubId < 0) return null
            return candidates.firstOrNull { it != failedSubId }
        }

        /** Sent-report codes that mean "this SIM could not reach the network", worth one retry on the other SIM. */
        fun isFailoverResultCode(resultCode: Int): Boolean = resultCode == SmsManager.RESULT_ERROR_NO_SERVICE ||
            resultCode == SmsManager.RESULT_ERROR_RADIO_OFF ||
            resultCode == SmsManager.RESULT_ERROR_GENERIC_FAILURE

        /**
         * Some SIMs make [SmsManager.divideMessage] read the SIM group id, which needs READ_PHONE_STATE;
         * without it the call throws even though SEND_SMS is granted. The SOS then falls back to UCS-2 parts.
         */
        fun divideForSending(manager: SmsManager, message: String): ArrayList<String> = try {
            manager.divideMessage(message)
        } catch (e: SecurityException) {
            Log.w(TAG, "Platform SMS splitter refused; splitting as UCS-2", e)
            SosSmsFormatter.splitUcs2(message)
        }
    }
}
