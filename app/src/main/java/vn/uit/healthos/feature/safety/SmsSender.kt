package vn.uit.healthos.feature.safety

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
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

data class SmsLaunchResult(val launch: SmsLaunch, val partCount: Int = 0)

/**
 * Hands an SOS SMS to the radio. Each part carries explicit sent/delivered PendingIntents addressed to
 * [SosEventReceiver], which records the real per-part outcome on the SOS event.
 */
@Singleton
class SmsSender @Inject constructor(
    @param:ApplicationContext private val context: Context,
) {
    fun hasPermission(): Boolean = ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.SEND_SMS,
    ) == PackageManager.PERMISSION_GRANTED

    fun send(
        eventId: String,
        phone: String,
        message: String,
        onParts: (Int) -> Unit = {},
    ): SmsLaunchResult {
        if (!hasPermission()) return SmsLaunchResult(SmsLaunch.NO_PERMISSION)
        val cleaned = phone.trim()
        val phoneKey = SosEvents.phoneKey(cleaned)
        if (phoneKey.isEmpty()) return SmsLaunchResult(SmsLaunch.INVALID_NUMBER)
        return try {
            val manager = smsManager() ?: return SmsLaunchResult(SmsLaunch.ERROR)
            val parts = divideForSending(manager, message)
            if (parts.isEmpty()) return SmsLaunchResult(SmsLaunch.ERROR)
            val sent = ArrayList<PendingIntent>(parts.size)
            val delivered = ArrayList<PendingIntent>(parts.size)
            parts.indices.forEach { part ->
                sent += SosEventReceiver.smsReportIntent(context, SosEventReceiver.ACTION_SMS_SENT, eventId, phoneKey, part)
                delivered += SosEventReceiver.smsReportIntent(
                    context,
                    SosEventReceiver.ACTION_SMS_DELIVERED,
                    eventId,
                    phoneKey,
                    part,
                )
            }
            onParts(parts.size)
            manager.sendMultipartTextMessage(cleaned, null, parts, sent, delivered)
            SmsLaunchResult(SmsLaunch.QUEUED, parts.size)
        } catch (e: SecurityException) {
            Log.w(TAG, "SMS permission rejected by telephony", e)
            SmsLaunchResult(SmsLaunch.NO_PERMISSION)
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "SMS rejected for invalid destination", e)
            SmsLaunchResult(SmsLaunch.INVALID_NUMBER)
        } catch (e: RuntimeException) {
            Log.w(TAG, "SMS could not be handed to the radio", e)
            SmsLaunchResult(SmsLaunch.ERROR)
        }
    }

    private fun smsManager(): SmsManager? {
        val subId = resolveSmsSubscriptionId(
            defaultSmsSubId = SmsManager.getDefaultSmsSubscriptionId(),
            defaultVoiceSubId = SubscriptionManager.getDefaultVoiceSubscriptionId(),
            defaultDataSubId = SubscriptionManager.getDefaultDataSubscriptionId(),
            defaultSubId = SubscriptionManager.getDefaultSubscriptionId(),
        )
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val base = context.getSystemService(SmsManager::class.java) ?: return null
            if (subId != SubscriptionManager.INVALID_SUBSCRIPTION_ID) {
                base.createForSubscriptionId(subId)
            } else {
                base
            }
        } else {
            @Suppress("DEPRECATION")
            if (subId != SubscriptionManager.INVALID_SUBSCRIPTION_ID) {
                SmsManager.getSmsManagerForSubscriptionId(subId)
            } else {
                SmsManager.getDefault()
            }
        }
    }

    internal companion object {
        const val TAG = "SmsSender"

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
        ): Int = sequenceOf(defaultSmsSubId, defaultVoiceSubId, defaultDataSubId, defaultSubId)
            .plus(activeSubIds.asSequence())
            .firstOrNull { it != invalidSubId && it >= 0 }
            ?: invalidSubId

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
