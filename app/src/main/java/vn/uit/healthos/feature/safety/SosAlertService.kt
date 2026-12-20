package vn.uit.healthos.feature.safety

import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Foreground host for an SOS that is not already hosted by [FallDetectionService] (manual SOS, widget, or a fall
 * SOS whose monitoring was switched off). It only keeps the process alive and the notification attached; the
 * countdown and dispatch belong to [SosController]. Must be started while the app is visible.
 */
@AndroidEntryPoint
class SosAlertService : Service() {

    @Inject
    lateinit var sosController: SosController

    @Inject
    lateinit var locationProvider: LocationProvider

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watchJob: Job? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val event = sosController.restore()
        val baseType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        val started = startForegroundWithOptionalLocation(
            service = this,
            notificationId = SosNotifications.SOS_NOTIFICATION_ID,
            notification = SosNotifications.forService(this, event),
            baseType = baseType,
            withLocation = intent != null && locationProvider.hasPermission(),
        )
        if (!started) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (event == null || !event.isActive) {
            finish(event)
            return START_NOT_STICKY
        }
        if (watchJob?.isActive != true) {
            watchJob = scope.launch {
                finish(sosController.event.first { it == null || !it.isActive })
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /** A finished SOS keeps its result notification; a cancelled one disappears with the service. */
    private fun finish(event: SosEvent?) {
        val keepResult = event?.phase == SosPhase.DONE
        ServiceCompat.stopForeground(
            this,
            if (keepResult) ServiceCompat.STOP_FOREGROUND_DETACH else ServiceCompat.STOP_FOREGROUND_REMOVE,
        )
        // Re-post as a plain notification so it is dismissible once detached from the service.
        if (keepResult) SosNotifications.post(this, event)
        stopSelf()
    }

    companion object {
        private const val TAG = "SosAlertService"

        /** Hosts the current SOS in the foreground. Returns false when the system refused the start. */
        fun host(context: Context): Boolean = try {
            ContextCompat.startForegroundService(context, Intent(context, SosAlertService::class.java))
            true
        } catch (e: IllegalStateException) {
            Log.w(TAG, "SOS host service not allowed to start", e)
            false
        } catch (e: SecurityException) {
            Log.w(TAG, "SOS host service rejected", e)
            false
        }
    }
}

/**
 * Starts [service] in the foreground with [baseType], adding the `location` type when requested so an SOS started
 * while the app is visible keeps GPS access after the app goes to the background. Uses the 4-arg [ServiceCompat]
 * helper on API 29+ so [withLocation] = false never triggers the manifest `location` type on API 29–33. Returns
 * false if even the [baseType] fallback is refused so the caller can stop cleanly without crashing.
 */
internal fun startForegroundWithOptionalLocation(
    service: Service,
    notificationId: Int,
    notification: Notification,
    baseType: Int,
    withLocation: Boolean,
): Boolean {
    if (withLocation) {
        try {
            ServiceCompat.startForeground(
                service,
                notificationId,
                notification,
                baseType or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION,
            )
            return true
        } catch (e: SecurityException) {
            Log.w("ForegroundStart", "Location foreground type refused; continuing without it", e)
        } catch (e: IllegalStateException) {
            Log.w("ForegroundStart", "Location foreground type not allowed; continuing without it", e)
        }
    }
    return try {
        ServiceCompat.startForeground(service, notificationId, notification, baseType)
        true
    } catch (e: SecurityException) {
        Log.w("ForegroundStart", "Foreground service start refused", e)
        false
    } catch (e: IllegalStateException) {
        Log.w("ForegroundStart", "Foreground service start not allowed", e)
        false
    }
}
