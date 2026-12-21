package vn.uit.healthos.core.data.outbox

import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.multibindings.Multibinds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import vn.uit.healthos.core.data.session.TokenStore

@HiltWorker
class OutboxWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val dao: OutboxDao,
    private val handlers: Map<String, @JvmSuppressWildcards OutboxHandler>,
    private val tokenStore: TokenStore,
    private val repository: OutboxRepository,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val processor = OutboxProcessor(
            store = dao,
            handlers = handlers,
            sessionUserId = { tokenStore.current()?.userId },
            log = { Log.w(TAG, it) },
        )
        // The immediate chain and a delayed retry can fire together; one run at a time keeps items from being sent twice.
        // A run is never cut off mid-send: scheduleSync() cancels the delayed retry, and cancelling a request the server
        // already took would leave its item queued to be sent again.
        val result = withContext(NonCancellable) { runLock.withLock { processor.run() } }
        // WorkManager's own exponential backoff grows to hours; schedule the retry ourselves with a capped delay.
        if (result == OutboxRunResult.RETRY) repository.scheduleRetry(inputData.getInt(KEY_ATTEMPT, 0) + 1)
        // Held items wait for the next sign-in, which schedules a new run.
        return Result.success()
    }

    companion object {
        /** A new name, so runs never queue behind a chain left in backoff by [LEGACY_UNIQUE_NAME]. */
        const val UNIQUE_NAME = "outbox-run"
        const val LEGACY_UNIQUE_NAME = "outbox-sync"
        const val RETRY_NAME = "outbox-retry"
        const val KEY_ATTEMPT = "attempt"
        private const val TAG = "OutboxWorker"
        private val runLock = Mutex()
    }
}

/** Declares the handler map so it can be empty until features register their handlers. */
@Module
@InstallIn(SingletonComponent::class)
interface OutboxHandlersModule {
    @Multibinds
    fun outboxHandlers(): Map<String, OutboxHandler>
}
