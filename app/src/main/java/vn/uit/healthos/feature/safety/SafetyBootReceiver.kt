package vn.uit.healthos.feature.safety

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import vn.uit.healthos.core.data.session.TokenStore
import javax.inject.Inject

/**
 * Restarts fall detection after a reboot or an app update when the user had it on. Both broadcasts exempt the app
 * from the background foreground-service start ban, and `health` is not among the types Android 15 blocks from
 * BOOT_COMPLETED. The `location` type is skipped because a background start never gets while-in-use location;
 * it comes back the next time monitoring is started from the visible app.
 */
@AndroidEntryPoint
class SafetyBootReceiver : BroadcastReceiver() {

    @Inject
    lateinit var safetyPreferences: SafetyPreferences

    @Inject
    lateinit var tokenStore: TokenStore

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val appContext = context.applicationContext
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                if (tokenStore.tokens.first() == null) return@launch
                if (!SosNotifications.canDeliverFallAlert(appContext)) return@launch
                if (safetyPreferences.current().fallDetectionEnabled) {
                    FallDetectionService.start(appContext, withLocation = false)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Could not restore fall detection after boot", e)
            } finally {
                pendingResult.finish()
            }
        }
    }

    private companion object {
        const val TAG = "SafetyBootReceiver"
    }
}
