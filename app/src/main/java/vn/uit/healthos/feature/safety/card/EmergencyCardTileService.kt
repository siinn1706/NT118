package vn.uit.healthos.feature.safety.card

import android.content.Intent
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.core.service.quicksettings.PendingIntentActivityWrapper
import androidx.core.service.quicksettings.TileServiceCompat
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import vn.uit.healthos.feature.safety.SafetyPreferences
import javax.inject.Inject

/** Quick Settings tile that opens the Emergency Health Card (unlocking first unless lock-screen display is enabled). */
@AndroidEntryPoint
class EmergencyCardTileService : TileService() {

    @Inject
    lateinit var safetyPreferences: SafetyPreferences

    override fun onStartListening() {
        super.onStartListening()
        qsTile?.apply {
            state = Tile.STATE_ACTIVE
            updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        val allowLocked = runBlocking(Dispatchers.IO) { safetyPreferences.current().showCardOnLockScreen }
        val openCard = Runnable {
            val intent = Intent(this, EmergencyCardActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val wrapper = PendingIntentActivityWrapper(
                this,
                7010,
                intent,
                0,
                false,
            )
            TileServiceCompat.startActivityAndCollapse(this, wrapper)
        }
        if (isLocked && !allowLocked) {
            unlockAndRun(openCard)
        } else {
            openCard.run()
        }
    }
}
