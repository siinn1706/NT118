package vn.uit.healthos.feature.safety.card

import android.app.PendingIntent
import android.content.Intent
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.core.service.quicksettings.PendingIntentActivityWrapper
import androidx.core.service.quicksettings.TileServiceCompat
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import vn.uit.healthos.feature.safety.SafetyPreferences
import javax.inject.Inject

/** Quick Settings tile that opens the Emergency Health Card (unlocking first unless lock-screen display is enabled). */
@AndroidEntryPoint
class EmergencyCardTileService : TileService() {

    @Inject
    lateinit var safetyPreferences: SafetyPreferences

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var listeningJob: Job? = null

    /** The lock-screen opt-in, kept fresh while the tile is visible; null until the first read lands. */
    private var showCardOnLockScreen: Boolean? = null

    override fun onStartListening() {
        super.onStartListening()
        qsTile?.apply {
            state = Tile.STATE_ACTIVE
            updateTile()
        }
        listeningJob?.cancel()
        listeningJob = scope.launch {
            safetyPreferences.state.collect { showCardOnLockScreen = it.showCardOnLockScreen }
        }
    }

    override fun onStopListening() {
        listeningJob?.cancel()
        listeningJob = null
        // The setting may change while the tile is hidden; never act on a value read before that.
        showCardOnLockScreen = null
        super.onStopListening()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onClick() {
        super.onClick()
        val cached = showCardOnLockScreen
        if (cached != null) {
            openCard(cached)
        } else {
            scope.launch { openCard(safetyPreferences.current().showCardOnLockScreen) }
        }
    }

    private fun openCard(allowLocked: Boolean) {
        val launchCard = Runnable {
            val intent = Intent(this, EmergencyCardActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra(EmergencyCardActivity.EXTRA_SHOW_WHEN_LOCKED, allowLocked)
            }
            val wrapper = PendingIntentActivityWrapper(
                this,
                7010,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT,
                false,
            )
            TileServiceCompat.startActivityAndCollapse(this, wrapper)
        }
        when (EmergencyCardLockPolicy.decide(showWhenLockedEnabled = allowLocked, isKeyguardLocked = isLocked)) {
            EmergencyCardLockAction.REQUEST_UNLOCK -> unlockAndRun(launchCard)
            EmergencyCardLockAction.SHOW, EmergencyCardLockAction.REQUIRE_APP_LOCK -> launchCard.run()
        }
    }
}
