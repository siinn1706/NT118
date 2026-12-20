package vn.uit.healthos.feature.meds

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import vn.uit.healthos.core.data.session.TokenStore
import java.util.concurrent.TimeUnit

/** Runs every 12 h to refresh the 48 h dose cache (when online) and reschedule exact alarms. */
@HiltWorker
class RescheduleWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val repository: MedsRepository,
    private val tokenStore: TokenStore,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        if (tokenStore.current() == null) return Result.success()
        repository.refreshAndReschedule()
        return Result.success()
    }

    companion object {
        const val UNIQUE_NAME = "healthos_meds_reschedule"
        const val IMMEDIATE_NAME = "healthos_meds_reschedule_now"

        fun schedulePeriodic(workManager: WorkManager) {
            val request = PeriodicWorkRequestBuilder<RescheduleWorker>(12, TimeUnit.HOURS).build()
            workManager.enqueueUniquePeriodicWork(
                UNIQUE_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        }

        fun enqueueNow(workManager: WorkManager) {
            val request = OneTimeWorkRequestBuilder<RescheduleWorker>().build()
            workManager.enqueueUniqueWork(
                IMMEDIATE_NAME,
                ExistingWorkPolicy.REPLACE,
                request,
            )
        }

        fun cancelPeriodic(workManager: WorkManager) {
            workManager.cancelUniqueWork(UNIQUE_NAME)
            workManager.cancelUniqueWork(IMMEDIATE_NAME)
        }
    }
}
