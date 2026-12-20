package vn.uit.healthos.feature.coach

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Re-runs the coach when its alarm fires, when the clock or time zone changes, and after a reboot or an app update
 * (both drop the alarm). Day boundaries need no broadcast: the alarm is already set for the next one. Not exported:
 * only the system and this app's own alarm can reach it.
 */
@AndroidEntryPoint
class CoachTickReceiver : BroadcastReceiver() {

    @Inject
    lateinit var coachRepository: CoachRepository

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in HANDLED_ACTIONS) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                if (intent.action in CLOCK_CHANGE_ACTIONS) {
                    coachRepository.onClockChanged()
                }
                coachRepository.recomputeLocal()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Coach tick failed: ${e.javaClass.simpleName}")
            } finally {
                pending.finish()
            }
        }
    }

    private companion object {
        const val TAG = "CoachTick"
        val CLOCK_CHANGE_ACTIONS = setOf(Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED)
        val HANDLED_ACTIONS = setOf(
            CoachTickScheduler.ACTION_TICK,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
        )
    }
}
