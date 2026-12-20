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
import vn.uit.healthos.feature.hydration.HydrationRepository
import vn.uit.healthos.feature.widget.HydrationWidget
import vn.uit.healthos.feature.widget.TodaySnapshotRepository
import vn.uit.healthos.feature.widget.WidgetAccess
import javax.inject.Inject

/**
 * The buttons on a coach notification. "+250 ml" re-checks the access rules first, like the widget button, because a
 * notification can outlive the session that posted it; "Để sau" only closes it (the moment stays logged as sent).
 */
@AndroidEntryPoint
class CoachNotificationReceiver : BroadcastReceiver() {

    @Inject
    lateinit var hydrationRepository: HydrationRepository

    @Inject
    lateinit var todaySnapshotRepository: TodaySnapshotRepository

    @Inject
    lateinit var notifier: CoachNotifier

    @Inject
    lateinit var coachRepository: CoachRepository

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action != ACTION_ADD_WATER && action != ACTION_DISMISS) return
        val id = intent.getIntExtra(EXTRA_NOTIFICATION_ID, -1)
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                if (action == ACTION_ADD_WATER && todaySnapshotRepository.access() == WidgetAccess.VISIBLE) {
                    hydrationRepository.addWater(HydrationWidget.CUP_ML)
                    coachRepository.recomputeLocal()
                }
                if (id >= 0) notifier.cancel(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Coach notification action failed: ${e.javaClass.simpleName}")
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_ADD_WATER = "vn.uit.healthos.coach.ADD_WATER"
        const val ACTION_DISMISS = "vn.uit.healthos.coach.DISMISS"
        const val EXTRA_NOTIFICATION_ID = "vn.uit.healthos.coach.NOTIFICATION_ID"
        private const val TAG = "CoachNotification"
    }
}
