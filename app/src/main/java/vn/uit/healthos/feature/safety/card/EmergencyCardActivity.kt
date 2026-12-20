package vn.uit.healthos.feature.safety.card

import vn.uit.healthos.core.data.session.AppLockManager
import vn.uit.healthos.core.data.session.AppPreferencesRepository
import vn.uit.healthos.core.designsystem.component.GlassIconButton
import vn.uit.healthos.feature.safety.SafetyGlassRoot
import com.kyant.shapes.RoundedRectangle
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material.icons.rounded.Close
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.MedicalServices
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import vn.uit.healthos.R
import vn.uit.healthos.core.designsystem.component.BentoCard
import vn.uit.healthos.core.designsystem.component.PrimaryButton
import vn.uit.healthos.feature.safety.SafetyLocalState
import vn.uit.healthos.feature.safety.SafetyPreferences
import javax.inject.Inject

internal enum class EmergencyCardLockAction { SHOW, REQUEST_UNLOCK, REQUIRE_APP_LOCK }

internal object EmergencyCardLockPolicy {
    fun decide(
        showWhenLockedEnabled: Boolean,
        isKeyguardLocked: Boolean,
        appLockEnabled: Boolean = false,
    ): EmergencyCardLockAction = when {
        showWhenLockedEnabled -> EmergencyCardLockAction.SHOW
        isKeyguardLocked -> EmergencyCardLockAction.REQUEST_UNLOCK
        appLockEnabled -> EmergencyCardLockAction.REQUIRE_APP_LOCK
        else -> EmergencyCardLockAction.SHOW
    }

    fun shouldUseFlagSecure(
        showWhenLockedEnabled: Boolean,
        appLockEnabled: Boolean,
    ): Boolean = appLockEnabled && !showWhenLockedEnabled

    fun shouldRelock(
        showWhenLockedEnabled: Boolean,
        appLockEnabled: Boolean,
        isAppLocked: Boolean,
        isKeyguardLocked: Boolean = false,
    ): Boolean = when {
        showWhenLockedEnabled -> false
        isKeyguardLocked -> true
        appLockEnabled && isAppLocked -> true
        else -> false
    }

    fun decideOnResume(
        showWhenLockedEnabled: Boolean,
        isKeyguardLocked: Boolean,
        appLockEnabled: Boolean,
        isAppLocked: Boolean,
        currentlyUnlocked: Boolean,
    ): EmergencyCardLockAction = when {
        showWhenLockedEnabled -> EmergencyCardLockAction.SHOW
        isKeyguardLocked -> EmergencyCardLockAction.REQUEST_UNLOCK
        appLockEnabled && (isAppLocked || !currentlyUnlocked) -> EmergencyCardLockAction.REQUIRE_APP_LOCK
        else -> EmergencyCardLockAction.SHOW
    }
}

/** Emergency Health Card with QR code and one-tap ICE call; shows over lock screen only when opted in. */
@AndroidEntryPoint
class EmergencyCardActivity : FragmentActivity() {

    @Inject
    lateinit var safetyPreferences: SafetyPreferences

    @Inject
    lateinit var preferencesRepository: AppPreferencesRepository

    @Inject
    lateinit var appLockManager: AppLockManager

    private var unlocked by mutableStateOf(false)
    private var showWhenLockedState by mutableStateOf(false)
    private var appLockEnabledState by mutableStateOf(true)
    private var authInProgress = false
    private var gateJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        // Apply lock-screen visibility synchronously in onCreate so WindowManager allows a cold start over
        // the keyguard (e.g. from the Quick Settings tile) without waiting for DataStore.
        val tileHint = intent.getBooleanExtra(EXTRA_SHOW_WHEN_LOCKED, false)
        val syncShowWhenLocked = safetyPreferences.showCardOnLockScreenSync(fallback = tileHint)
        showWhenLockedState = syncShowWhenLocked
        setShowWhenLocked(syncShowWhenLocked)
        setTurnScreenOn(syncShowWhenLocked)
        if (!syncShowWhenLocked) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }

        // Immediately hide card content whenever app lock engages (e.g. returning after inactivity timeout)
        // and prompt for authentication again if the activity is already started.
        lifecycleScope.launch {
            appLockManager.isLocked.collect { locked ->
                if (
                    locked &&
                    EmergencyCardLockPolicy.shouldRelock(
                        showWhenLockedEnabled = showWhenLockedState,
                        appLockEnabled = appLockEnabledState,
                        isAppLocked = true,
                    )
                ) {
                    unlocked = false
                    if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) && !authInProgress) {
                        evaluateLockGate()
                    }
                }
            }
        }

        setContent {
            SafetyGlassRoot(preferencesRepository, alert = false) {
                val isAppLocked by appLockManager.isLocked.collectAsStateWithLifecycle()
                val canShowCard = unlocked && !EmergencyCardLockPolicy.shouldRelock(
                    showWhenLockedEnabled = showWhenLockedState,
                    appLockEnabled = appLockEnabledState,
                    isAppLocked = isAppLocked,
                )
                if (canShowCard) {
                    val local by safetyPreferences.state.collectAsStateWithLifecycle(initialValue = SafetyLocalState())
                    EmergencyCardScreen(
                        local = local,
                        onCallIce = ::dialEmergencyContact,
                        onClose = { finish() },
                    )
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        val keyguardLocked = getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
        if (
            EmergencyCardLockPolicy.shouldRelock(
                showWhenLockedEnabled = showWhenLockedState,
                appLockEnabled = appLockEnabledState,
                isAppLocked = appLockManager.isLocked.value,
                isKeyguardLocked = keyguardLocked,
            )
        ) {
            unlocked = false
        }
        evaluateLockGate()
    }

    private fun evaluateLockGate() {
        if (authInProgress) return
        gateJob?.cancel()
        gateJob = lifecycleScope.launch {
            val showWhenLocked = safetyPreferences.current().showCardOnLockScreen
            val appLockEnabled = preferencesRepository.preferences.first().appLockEnabled
            showWhenLockedState = showWhenLocked
            appLockEnabledState = appLockEnabled
            setShowWhenLocked(showWhenLocked)
            setTurnScreenOn(showWhenLocked)
            if (EmergencyCardLockPolicy.shouldUseFlagSecure(showWhenLocked, appLockEnabled)) {
                window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }

            val keyguard = getSystemService(KeyguardManager::class.java)
            val isKeyguardLocked = keyguard?.isKeyguardLocked == true
            val isAppLocked = appLockManager.isLocked.value
            if (
                EmergencyCardLockPolicy.shouldRelock(
                    showWhenLockedEnabled = showWhenLocked,
                    appLockEnabled = appLockEnabled,
                    isAppLocked = isAppLocked,
                    isKeyguardLocked = isKeyguardLocked,
                )
            ) {
                unlocked = false
            }

            val action = EmergencyCardLockPolicy.decideOnResume(
                showWhenLockedEnabled = showWhenLocked,
                isKeyguardLocked = isKeyguardLocked,
                appLockEnabled = appLockEnabled,
                isAppLocked = isAppLocked,
                currentlyUnlocked = unlocked,
            )
            when (action) {
                EmergencyCardLockAction.SHOW -> unlocked = true
                EmergencyCardLockAction.REQUEST_UNLOCK -> {
                    unlocked = false
                    if (keyguard == null) {
                        finish()
                    } else {
                        authInProgress = true
                        keyguard.requestDismissKeyguard(
                            this@EmergencyCardActivity,
                            object : KeyguardManager.KeyguardDismissCallback() {
                                override fun onDismissSucceeded() {
                                    authInProgress = false
                                    if (appLockEnabled && appLockManager.isLocked.value) {
                                        evaluateLockGate()
                                    } else {
                                        unlocked = true
                                    }
                                }

                                override fun onDismissCancelled() {
                                    authInProgress = false
                                    finish()
                                }

                                override fun onDismissError() {
                                    authInProgress = false
                                    finish()
                                }
                            },
                        )
                    }
                }
                EmergencyCardLockAction.REQUIRE_APP_LOCK -> {
                    unlocked = false
                    if (!appLockManager.canAuthenticate(this@EmergencyCardActivity)) {
                        finish()
                    } else {
                        authInProgress = true
                        appLockManager.authenticate(
                            activity = this@EmergencyCardActivity,
                            title = getString(R.string.lock_prompt_title),
                            subtitle = getString(R.string.lock_prompt_subtitle),
                            onSuccess = {
                                authInProgress = false
                                unlocked = true
                            },
                            onError = {
                                authInProgress = false
                                finish()
                            },
                        )
                    }
                }
            }
        }
    }

    private fun dialEmergencyContact(phone: String) {
        val dial = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$phone"))
        val keyguard = getSystemService(KeyguardManager::class.java)
        if (keyguard?.isKeyguardLocked == true) {
            keyguard.requestDismissKeyguard(
                this,
                object : KeyguardManager.KeyguardDismissCallback() {
                    override fun onDismissSucceeded() {
                        runCatching { startActivity(dial) }
                    }
                },
            )
        } else {
            runCatching { startActivity(dial) }
        }
    }

    companion object {
        const val EXTRA_SHOW_WHEN_LOCKED = "extra_show_when_locked"

        /**
         * Opens the card in its own task (the activity declares an empty task affinity), so bringing the
         * singleTask MainActivity forward from a shortcut or the launcher never clears the card off the stack.
         */
        fun openIntent(context: Context, showWhenLocked: Boolean? = null): Intent =
            Intent(context, EmergencyCardActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .apply { if (showWhenLocked != null) putExtra(EXTRA_SHOW_WHEN_LOCKED, showWhenLocked) }
    }
}

@Composable
private fun EmergencyCardScreen(
    local: SafetyLocalState,
    onCallIce: (String) -> Unit,
    onClose: () -> Unit,
) {
    val qrBitmap = remember(local.shareUrl) {
        local.shareUrl?.let { QrGenerator.generate(it, sizePx = 560) }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .systemBarsPadding()
                .padding(horizontal = 24.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // Reads like a sheet: a glass close button at the top start, then the title.
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                GlassIconButton(onClick = onClose, contentDescription = stringResource(R.string.action_close)) {
                    Icon(Icons.Rounded.Close, contentDescription = null)
                }
                Icon(
                    Icons.Rounded.MedicalServices,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.tertiary,
                )
                Text(
                    text = stringResource(R.string.safety_card_title),
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.semantics { heading() },
                )
            }

            BentoCard(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = local.cardFullName.ifBlank { stringResource(R.string.profile_default_user) },
                    style = MaterialTheme.typography.titleLarge,
                )
                if (local.cardBloodType.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.profile_blood_type_badge, local.cardBloodType),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.tertiary,
                    )
                }
                if (local.cardAllergies.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = stringResource(R.string.safety_card_allergies, local.cardAllergies),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                if (local.cardConditions.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.safety_card_conditions, local.cardConditions),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }

            if (qrBitmap != null) {
                BentoCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        // A solid white plate keeps the scan contrast whatever the frost behind it.
                        Image(
                            bitmap = qrBitmap.asImageBitmap(),
                            contentDescription = stringResource(R.string.safety_card_qr_cd),
                            modifier = Modifier
                                .clip(RoundedRectangle(16.dp))
                                .background(Color.White)
                                .padding(12.dp)
                                .size(220.dp),
                        )
                        Text(
                            text = stringResource(R.string.safety_card_scan_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            if (local.cardPrimaryContactPhone.isNotBlank()) {
                PrimaryButton(
                    text = stringResource(
                        R.string.safety_call_ice,
                        local.cardPrimaryContactName.ifBlank { local.cardPrimaryContactPhone },
                    ),
                    onClick = { onCallIce(local.cardPrimaryContactPhone) },
                    leadingIcon = Icons.Rounded.Call,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}
