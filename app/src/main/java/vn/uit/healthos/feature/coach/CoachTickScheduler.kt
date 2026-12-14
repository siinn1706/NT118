package vn.uit.healthos.feature.coach

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** When the next tick fires and whether it must be exact. */
data class TickPlan(val triggerAtMs: Long, val exact: Boolean)

/**
 * Keeps exactly one alarm that wakes the coach when its current moment ends, so the nudge changes on time even when
 * the app is not running and the phone is dozing. Time-critical moments (a class about to start, bedtime) get an
 * exact alarm; the rest tolerate the system batching them.
 */
@Singleton
class CoachTickScheduler @Inject constructor(
    @param:ApplicationContext private val context: Context,
) {
    private val alarmManager: AlarmManager? get() = context.getSystemService(AlarmManager::class.java)

    fun schedule(plan: TickPlan) {
        val manager = alarmManager ?: return
        val pending = pendingIntent(PendingIntent.FLAG_UPDATE_CURRENT) ?: return
        val canExact = plan.exact &&
            (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || manager.canScheduleExactAlarms())
        runCatching {
            if (canExact) {
                manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, plan.triggerAtMs, pending)
            } else {
                manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, plan.triggerAtMs, pending)
            }
        }.onFailure {
            // Exact alarms can be revoked at any time; fall back to a batched one rather than losing the tick.
            runCatching { manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, plan.triggerAtMs, pending) }
        }
    }

    fun cancel() {
        val manager = alarmManager ?: return
        val pending = pendingIntent(PendingIntent.FLAG_NO_CREATE) ?: return
        manager.cancel(pending)
        pending.cancel()
    }

    private fun pendingIntent(flag: Int): PendingIntent? = PendingIntent.getBroadcast(
        context,
        REQUEST_CODE,
        Intent(context, CoachTickReceiver::class.java).setAction(ACTION_TICK),
        PendingIntent.FLAG_IMMUTABLE or flag,
    )

    companion object {
        const val ACTION_TICK = "vn.uit.healthos.coach.TICK"
        private const val REQUEST_CODE = 7301

        /** Never fire sooner than this, so a boundary that is already due cannot make the alarm loop. */
        const val MIN_DELAY_MS = 30_000L

        private val EXACT_MOMENTS = setOf(CoachMoment.PRE_EVENT_FUEL, CoachMoment.BEDTIME_WINDDOWN)

        /** [nextMoment] is the moment expected once [validUntilMs] passes. */
        fun plan(nowMs: Long, validUntilMs: Long, nextMoment: CoachMoment): TickPlan =
            TickPlan(
                triggerAtMs = maxOf(validUntilMs, nowMs + MIN_DELAY_MS),
                exact = nextMoment in EXACT_MOMENTS,
            )
    }
}
