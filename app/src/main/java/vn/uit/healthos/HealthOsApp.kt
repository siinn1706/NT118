package vn.uit.healthos

import android.app.Application
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import vn.uit.healthos.core.data.outbox.OutboxRepository
import vn.uit.healthos.core.data.session.AppLockManager
import vn.uit.healthos.core.data.session.SessionCleaner
import vn.uit.healthos.core.data.session.SessionEvents
import vn.uit.healthos.feature.coach.CoachRepository
import vn.uit.healthos.feature.widget.WidgetAppStateWatcher
import vn.uit.healthos.feature.widget.WidgetUpdater
import javax.inject.Inject
import vn.uit.healthos.core.network.RealtimeSocket

@HiltAndroidApp
class HealthOsApp : Application(), Configuration.Provider {

    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    @Inject
    lateinit var outboxRepository: OutboxRepository

    @Inject
    lateinit var appLockManager: AppLockManager

    @Inject
    lateinit var widgetUpdater: WidgetUpdater

    @Inject
    lateinit var widgetAppStateWatcher: WidgetAppStateWatcher

    @Inject
    lateinit var coachRepository: CoachRepository

    /** Friend requests and direct messages arrive in real time anywhere in the app, not only on the friends screens. */
    @Inject
    lateinit var realtimeSocket: RealtimeSocket

    @Inject
    lateinit var sessionEvents: SessionEvents

    @Inject
    lateinit var sessionCleaner: SessionCleaner

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().setWorkerFactory(workerFactory).build()

    override fun onCreate() {
        super.onCreate()
        // Always clean up expired sessions even when the app is in the background or behind AppLockOverlay.
        appScope.launch {
            sessionEvents.expired.collect {
                sessionCleaner.onSessionExpired()
            }
        }
        realtimeSocket.start()
        appLockManager.register()
        // Drain anything left in the outbox from a previous session once the network is available.
        outboxRepository.scheduleSync()
        appScope.launch { outboxRepository.retireLegacyWork() }
        // Widgets use updatePeriodMillis=0; this keeps them current across midnight and server refreshes.
        widgetUpdater.schedulePeriodicRefresh()
        widgetAppStateWatcher.start()
        coachRepository.start(appScope)
    }
}
