package vn.uit.healthos.feature.coach

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import vn.uit.healthos.R
import vn.uit.healthos.core.data.session.AppPreferencesRepository
import vn.uit.healthos.core.data.session.TokenStore
import vn.uit.healthos.feature.meds.DoseCacheDao
import vn.uit.healthos.feature.widget.NextDoseSelector
import vn.uit.healthos.feature.widget.NextDoseWidget
import vn.uit.healthos.feature.widget.WidgetIntents
import java.time.ZonedDateTime
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Turns the current nudge into a push notification when [NudgePolicy] allows it. The decision and the send log are
 * written in one DataStore edit, so two runs at the same moment cannot both send.
 */
@Singleton
class CoachNotifier @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val store: CoachStore,
    private val tokenStore: TokenStore,
    private val preferencesRepository: AppPreferencesRepository,
    private val doseCacheDao: DoseCacheDao,
    private val json: Json,
) {
    private val notificationManager: NotificationManager? get() = context.getSystemService(NotificationManager::class.java)

    /** Never throws: a failed notification must not break the recompute that triggered it. */
    suspend fun maybeNotify(nudge: CoachNudge, sleepWindow: SleepWindow, now: ZonedDateTime = ZonedDateTime.now()) {
        try {
            cancelOtherMoments(nudge.moment)
            if (nudge.moment !in NudgePolicy.NOTIFIABLE) return
            val prefs = preferencesRepository.current()
            val spec = CoachNotificationPolicy.resolve(tokenStore.current() != null, prefs.appLockEnabled)
            val nowMs = now.toInstant().toEpochMilli()
            val base = NudgeInputs(
                signedIn = spec.send,
                masterEnabled = prefs.coachNotificationsEnabled,
                notificationsAllowed = NotificationManagerCompat.from(context).areNotificationsEnabled(),
                appInForeground = ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED),
                now = now,
                sleepWindow = sleepWindow,
                nudge = nudge,
                nextDoseAtMs = nextDoseAtMs(nowMs),
                log = NotificationLog(),
            )
            var decision = NudgeDecision.SIGNED_OUT
            store.dataStore.edit { stored ->
                val log = stored[LOG_KEY]?.let(::decodeLog) ?: NotificationLog()
                decision = NudgePolicy.decide(base.copy(log = log))
                if (decision == NudgeDecision.SEND) {
                    val updated = NudgePolicy.record(log, NudgePolicy.dayKey(base), nudge.moment, nowMs)
                    stored[LOG_KEY] = json.encodeToString(NotificationLog.serializer(), updated)
                }
            }
            if (decision == NudgeDecision.SEND) post(nudge, spec)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Coach notification failed: ${e.javaClass.simpleName}")
        }
    }

    fun cancel(id: Int) {
        notificationManager?.cancel(id)
    }

    /** Removes every coach notification still showing, e.g. after sign-out. */
    fun cancelAll() {
        CoachMoment.entries.forEach { cancel(notificationId(it)) }
    }

    private fun cancelOtherMoments(current: CoachMoment) {
        CoachMoment.entries.filter { it != current }.forEach { cancel(notificationId(it)) }
    }

    private suspend fun nextDoseAtMs(nowMs: Long): Long? {
        val doses = doseCacheDao.getInWindow(nowMs - NextDoseSelector.LOOKBACK_MS, nowMs + NextDoseSelector.LOOKAHEAD_MS)
        val next = NextDoseSelector.select(doses, nowMs, NextDoseWidget.MED_ZONE).next ?: return null
        return NextDoseSelector.dueAtMs(next)
    }

    private fun post(nudge: CoachNudge, spec: CoachNotificationSpec) {
        val manager = notificationManager ?: return
        val channel = CoachNotificationPolicy.channelFor(nudge.moment) ?: return
        ensureChannels(manager)
        val id = notificationId(nudge.moment)
        val genericTitle = context.getString(R.string.coach_notification_generic_title)
        val genericBody = context.getString(R.string.coach_notification_generic_body)
        val publicVersion = NotificationCompat.Builder(context, channel.id)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(genericTitle)
            .setContentText(genericBody)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .build()

        val builder = NotificationCompat.Builder(context, channel.id)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(CoachNotificationPolicy.text(spec, genericTitle) { nudge.title })
            .setContentText(CoachNotificationPolicy.text(spec, genericBody) { nudge.body })
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setVisibility(spec.visibility)
            .setPublicVersion(publicVersion)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(activityIntent(id, WidgetIntents.Destination.COACH))

        when (nudge.action) {
            CoachAction.LOG_WATER -> builder.addAction(
                action(context.getString(R.string.coach_action_water), receiverIntent(CoachNotificationReceiver.ACTION_ADD_WATER, id), spec),
            )
            CoachAction.LOG_MEAL -> builder.addAction(
                action(context.getString(R.string.coach_action_meal), activityIntent(id + MEAL_REQUEST_OFFSET, WidgetIntents.Destination.MEAL_SNAP), spec),
            )
            else -> Unit
        }
        builder.addAction(action(context.getString(R.string.coach_notification_later), receiverIntent(CoachNotificationReceiver.ACTION_DISMISS, id), spec))

        manager.notify(id, builder.build())
    }

    private fun action(label: String, intent: PendingIntent, spec: CoachNotificationSpec): NotificationCompat.Action =
        NotificationCompat.Action.Builder(0, label, intent).setAuthenticationRequired(spec.requireActionAuth).build()

    private fun activityIntent(requestCode: Int, destination: WidgetIntents.Destination): PendingIntent =
        PendingIntent.getActivity(
            context,
            requestCode,
            WidgetIntents.open(context, destination),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    private fun receiverIntent(action: String, id: Int): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            id * ACTION_REQUEST_FACTOR + action.hashCode().and(0xFF),
            Intent(context, CoachNotificationReceiver::class.java)
                .setAction(action)
                .putExtra(CoachNotificationReceiver.EXTRA_NOTIFICATION_ID, id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    private fun ensureChannels(manager: NotificationManager) {
        CoachChannel.entries.forEach { channel ->
            if (manager.getNotificationChannel(channel.id) != null) return@forEach
            val (name, description) = when (channel) {
                CoachChannel.WATER -> R.string.coach_channel_water_name to R.string.coach_channel_water_desc
                CoachChannel.MEAL -> R.string.coach_channel_meal_name to R.string.coach_channel_meal_desc
                CoachChannel.BEDTIME -> R.string.coach_channel_bedtime_name to R.string.coach_channel_bedtime_desc
                CoachChannel.PRE_EVENT -> R.string.coach_channel_pre_event_name to R.string.coach_channel_pre_event_desc
            }
            manager.createNotificationChannel(
                NotificationChannel(channel.id, context.getString(name), NotificationManager.IMPORTANCE_DEFAULT).apply {
                    this.description = context.getString(description)
                    lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                },
            )
        }
    }

    private fun decodeLog(raw: String): NotificationLog? =
        runCatching { json.decodeFromString(NotificationLog.serializer(), raw) }.getOrNull()

    companion object {
        private const val TAG = "CoachNotifier"
        private const val ID_BASE = 7400
        private const val MEAL_REQUEST_OFFSET = 100
        private const val ACTION_REQUEST_FACTOR = 1000
        private val LOG_KEY = stringPreferencesKey("notification_log")

        fun notificationId(moment: CoachMoment): Int = ID_BASE + moment.ordinal
    }
}
