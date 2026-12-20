package vn.uit.healthos.feature.meds

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.work.WorkManager
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import vn.uit.healthos.core.data.session.TokenStore
import javax.inject.Inject

/**
 * Reschedules cached future dose alarms after a reboot, app update, manual clock change, or timezone change
 * while a session is signed in. On [Intent.ACTION_TIMEZONE_CHANGED], also enqueues [RescheduleWorker] to refresh
 * the server-computed schedule in the new timezone.
 */
@AndroidEntryPoint
class BootReceiver : BroadcastReceiver() {

    @Inject
    lateinit var doseCacheDao: DoseCacheDao

    @Inject
    lateinit var alarmScheduler: DoseAlarmScheduler

    @Inject
    lateinit var tokenStore: TokenStore

    @Inject
    lateinit var workManager: WorkManager

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action !in HANDLED_ACTIONS) return
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                if (tokenStore.tokens.first() == null) return@launch
                val now = System.currentTimeMillis()
                val upcoming = doseCacheDao.upcomingPending(now)
                alarmScheduler.scheduleAll(upcoming, now)
                if (action == Intent.ACTION_TIMEZONE_CHANGED) {
                    RescheduleWorker.schedulePeriodic(workManager)
                    RescheduleWorker.enqueueNow(workManager)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Could not reschedule dose alarms", e)
            } finally {
                pendingResult.finish()
            }
        }
    }

    private companion object {
        const val TAG = "BootReceiver"
        val HANDLED_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
        )
    }
}
