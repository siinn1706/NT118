package vn.uit.healthos.feature.coach

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.util.concurrent.TimeUnit

/** Upgrades the phone-written sentence to the server's wording once the network allows. */
@HiltWorker
class CoachAiWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val coachRepository: CoachRepository,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = when (coachRepository.upgradeWithAi()) {
        AiUpgradeOutcome.DONE -> Result.success()
        AiUpgradeOutcome.RETRY -> if (runAttemptCount < MAX_ATTEMPTS) Result.retry() else Result.success()
    }

    companion object {
        const val WORK_NAME = "coach_ai_upgrade"
        private const val MAX_ATTEMPTS = 3

        /** One request at a time: a newer moment replaces an older one still waiting for the network. */
        fun enqueue(workManager: WorkManager) {
            val request = OneTimeWorkRequestBuilder<CoachAiWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            workManager.enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.REPLACE, request)
        }

        fun cancel(workManager: WorkManager) {
            workManager.cancelUniqueWork(WORK_NAME)
        }
    }
}
