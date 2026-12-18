package vn.uit.healthos.core.data.session

import android.util.Log
import androidx.work.WorkManager
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.Multibinds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import vn.uit.healthos.core.data.db.UserDataDao
import vn.uit.healthos.core.data.outbox.OutboxRepository
import vn.uit.healthos.core.data.outbox.OutboxRetention
import vn.uit.healthos.feature.meds.RescheduleWorker
import vn.uit.healthos.feature.steps.StepServicePolicy
import vn.uit.healthos.feature.steps.StepSession
import vn.uit.healthos.feature.steps.StepSyncWorker
import vn.uit.healthos.feature.widget.WidgetKind
import vn.uit.healthos.feature.widget.WidgetUpdater
import javax.inject.Inject
import javax.inject.Singleton

/**
 * A feature's hook for wiping state it keeps outside Room (alarms, DataStore, cached ids).
 * Register with `@Binds @IntoSet`.
 */
fun interface UserDataCleanup {
    suspend fun clear()

    /** Called instead of [clear] when a different account signs in. */
    suspend fun clearForAccountSwitch() = clear()

    /**
     * Called when the session ends, by sign-out or expiry. The data stays for the user's return, but anything still
     * on screen outside the app (a posted notification) must not outlive the session.
     */
    suspend fun onSessionEnded() = Unit
}

/**
 * Decides what local state survives a session change:
 * - explicit sign-out wipes the account's local data but keeps its nutrition targets for the next sign-in;
 * - session expiry keeps everything, since the same user usually signs straight back in;
 * - a different account signing in wipes everything left by the previous one, targets included, drops kept SOS
 *   emails it does not own, and restarts the phone's step count at zero so the previous account's steps are never
 *   synced as the new one's.
 *
 * Widgets are refreshed after each change so they never keep showing the previous session's numbers.
 */
@Singleton
class SessionCleaner @Inject constructor(
    private val preferences: AppPreferencesRepository,
    private val appLockManager: AppLockManager,
    private val userDataDao: UserDataDao,
    private val outboxRepository: OutboxRepository,
    private val stepSession: StepSession,
    private val workManager: WorkManager,
    private val widgetUpdater: WidgetUpdater,
    private val cleanups: Set<@JvmSuppressWildcards UserDataCleanup>,
) {
    private val expiryMutex = Mutex()

    suspend fun onSignedIn(userId: String) {
        val owner = preferences.localDataOwner()
        if (owner != null && owner != userId) {
            clearUserData(accountSwitch = true)
            preferences.clearNutritionTargets()
            preferences.resetForAccountSwitch()
            appLockManager.clearOnSignOut()
        }
        if (OutboxRetention.dropsUnownedKeptItems(previousOwner = owner, userId = userId)) {
            userDataDao.clearKeptOutboxNotOwnedBy(userId)
        }
        if (StepServicePolicy.shouldResetStepsOnSignIn(previousOwner = owner, userId = userId)) {
            stepSession.onAccountChanged()
        }
        preferences.setLocalDataOwner(userId)
        // The session tokens are saved right after this returns; WidgetAppStateWatcher refreshes the widgets again
        // once they are, so the signed-in state shows up.
        widgetUpdater.requestUpdateAll()
    }

    suspend fun onSignedOut() {
        stepSession.onSignedOut()
        workManager.cancelUniqueWork(StepSyncWorker.UNIQUE_NAME)
        RescheduleWorker.cancelPeriodic(workManager)
        clearUserData()
        onSessionExpired()
    }

    suspend fun onSessionExpired() = expiryMutex.withLock {
        preferences.clearSessionScoped()
        appLockManager.clearOnSignOut()
        runEach { it.onSessionEnded() }
        widgetUpdater.update(WidgetKind.entries)
    }

    private suspend fun clearUserData(accountSwitch: Boolean = false) {
        outboxRepository.cancelSync()
        // Run feature cleanups BEFORE wiping Room so MedsRepository can read `dose_cache` and cancel active alarms.
        runEach { if (accountSwitch) it.clearForAccountSwitch() else it.clear() }
        userDataDao.clearAll()
    }

    /** Runs [action] on every cleanup; one that fails is logged and does not stop the others. */
    private suspend fun runEach(action: suspend (UserDataCleanup) -> Unit) {
        cleanups.forEach { cleanup ->
            try {
                action(cleanup)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "User data cleanup failed", e)
            }
        }
    }

    private companion object {
        const val TAG = "SessionCleaner"
    }
}

@Module
@InstallIn(SingletonComponent::class)
interface UserDataCleanupModule {
    @Multibinds
    fun userDataCleanups(): Set<UserDataCleanup>
}
