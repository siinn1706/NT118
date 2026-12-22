package vn.uit.healthos

import android.content.Intent
import androidx.activity.viewModels
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import vn.uit.healthos.core.ui.IncomingSharedImage
import vn.uit.healthos.feature.coach.breathing.BreathingMode
import vn.uit.healthos.feature.meals.SnapDestination
import vn.uit.healthos.feature.widget.WidgetIntents
import vn.uit.healthos.navigation.ChatRoute
import vn.uit.healthos.navigation.HomeRoute
import vn.uit.healthos.navigation.MedsRoute
import vn.uit.healthos.navigation.PpgRoute
import vn.uit.healthos.navigation.SafetyRoute
import java.io.File
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Emergency
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.work.WorkManager
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import vn.uit.healthos.core.data.session.AppLockManager
import vn.uit.healthos.core.data.session.AppPreferences
import vn.uit.healthos.core.data.session.AppPreferencesRepository
import vn.uit.healthos.core.data.session.SessionRepository
import vn.uit.healthos.core.designsystem.component.BentoCard
import vn.uit.healthos.core.designsystem.component.GlassBanner
import vn.uit.healthos.core.designsystem.component.GlassBannerTone
import vn.uit.healthos.core.designsystem.component.PlainButton
import vn.uit.healthos.core.designsystem.component.PrimaryButton
import vn.uit.healthos.core.designsystem.component.VitalOrb
import vn.uit.healthos.core.designsystem.glass.AmbientBackground
import vn.uit.healthos.core.designsystem.glass.GlassRoot
import vn.uit.healthos.core.designsystem.theme.AccentPreset
import vn.uit.healthos.core.designsystem.theme.BackgroundStyle
import vn.uit.healthos.core.designsystem.theme.HealthOsTheme
import vn.uit.healthos.core.designsystem.theme.ThemeMode
import vn.uit.healthos.feature.auth.AuthRepository
import vn.uit.healthos.feature.coach.SleepScheduleResolver
import vn.uit.healthos.feature.healthconnect.HealthConnectHub
import vn.uit.healthos.feature.profile.NutritionTargetRestorer
import vn.uit.healthos.feature.profile.ProfileRepository
import vn.uit.healthos.feature.safety.FallDetectionService
import vn.uit.healthos.feature.safety.SafetyPreferences
import vn.uit.healthos.feature.safety.SosController
import vn.uit.healthos.feature.safety.SosCountdownActivity
import vn.uit.healthos.feature.safety.SosNotifications
import vn.uit.healthos.feature.safety.SosPhase
import vn.uit.healthos.navigation.AppNavHost
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : FragmentActivity() {

    @Inject
    lateinit var sessionRepository: SessionRepository

    @Inject
    lateinit var preferencesRepository: AppPreferencesRepository

    @Inject
    lateinit var appLockManager: AppLockManager

    @Inject
    lateinit var authRepository: AuthRepository

    @Inject
    lateinit var nutritionTargetRestorer: NutritionTargetRestorer

    @Inject
    lateinit var profileRepository: ProfileRepository

    @Inject
    lateinit var sleepScheduleResolver: SleepScheduleResolver

    @Inject
    lateinit var healthConnectHub: HealthConnectHub

    @Inject
    lateinit var safetyPreferences: SafetyPreferences

    @Inject
    lateinit var sosController: SosController

    @Inject
    lateinit var workManager: WorkManager

    /** The splash screen stays up until the preferences and the lock state are known. */
    @Volatile
    private var contentReady = false

    /** Activity-scoped launch queue backed by [SavedStateHandle] so pending widget/shortcut/share actions survive rotation. */
    private val launchViewModel: MainLaunchViewModel by viewModels()

    override fun onStart() {
        super.onStart()
        // Health Connect can only be read in the foreground; sleep keeps to once a day and HC hub keeps to 5-min throttle
        // strictly for the signed-in account that opted in.
        lifecycleScope.launch { runCatching { sleepScheduleResolver.refreshPhoneEstimate() } }
        lifecycleScope.launch {
            runCatching {
                if (sessionRepository.isSignedIn.first()) {
                    healthConnectHub.syncForegroundIfNeeded()
                }
            }
        }
        // Re-upgrade fall detection with while-in-use location permission after reboot or OEM process kills.
        lifecycleScope.launch {
            runCatching {
                if (
                    sessionRepository.isSignedIn.first() &&
                    safetyPreferences.current().fallDetectionEnabled &&
                    SosNotifications.canDeliverFallAlert(this@MainActivity)
                ) {
                    FallDetectionService.start(this@MainActivity, withLocation = true)
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) captureLaunchIntent(intent)
        lifecycleScope.launch {
            sessionRepository.expired.collect {
                launchViewModel.clearAll(cacheDir)
            }
        }
        enableEdgeToEdge()
        // Until the app lock setting is known, assume it is on: health data must never reach a screenshot, a screen
        // recording or the recents thumbnail during the first frames.
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        splash.setKeepOnScreenCondition { !contentReady }
        setContent {
            val prefs by preferencesRepository.preferences.collectAsStateWithLifecycle<AppPreferences?>(initialValue = null)
            val signedInFlow = remember(sessionRepository) { sessionRepository.isSignedIn.map<Boolean, Boolean?> { it } }
            val signedIn by signedInFlow.collectAsStateWithLifecycle(initialValue = null)
            val isLocked by appLockManager.isLocked.collectAsStateWithLifecycle()
            val launchState by launchViewModel.state.collectAsStateWithLifecycle()
            val sosEvent by sosController.event.collectAsStateWithLifecycle()
            val loaded = prefs
            var wasSignedIn by remember { mutableStateOf(false) }

            LaunchedEffect(signedIn, launchState) {
                when (signedIn) {
                    true -> wasSignedIn = true
                    false -> {
                        if (shouldClearPendingLaunchState(wasSignedIn, signedIn = false, hasPending = launchState.hasPending)) {
                            launchViewModel.clearAll(cacheDir)
                        }
                        wasSignedIn = false
                    }
                    null -> Unit
                }
            }

            // Auto-launch the full-screen countdown whenever an SOS is counting down so the 5 s cancel window is
            // never missed while the user is in MainActivity.
            LifecycleResumeEffect(sosEvent?.id, sosEvent?.phase) {
                if (sosEvent?.phase == SosPhase.COUNTDOWN) {
                    startActivity(SosCountdownActivity.openIntent(this@MainActivity))
                }
                onPauseOrDispose { }
            }
            val gate = resolveLockGate(
                prefsLoaded = loaded != null,
                lockEnabled = loaded?.appLockEnabled == true,
                signedIn = signedIn,
                isLocked = isLocked,
                coldStartSettled = ColdStartLock.settled,
            )
            SideEffect {
                if (gate != LockGate.Unknown) contentReady = true
                if (isLocked || gate == LockGate.Open) ColdStartLock.settled = true
            }
            LaunchedEffect(loaded?.appLockEnabled) {
                val enabled = loaded?.appLockEnabled ?: return@LaunchedEffect
                if (enabled) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
            }

            HealthOsTheme(
                themeMode = loaded?.themeMode ?: ThemeMode.SYSTEM,
                dynamicColor = loaded?.dynamicColor ?: false,
                accentPreset = loaded?.accentPreset ?: AccentPreset.Default,
                backgroundStyle = loaded?.backgroundStyle ?: BackgroundStyle.Default,
                reducedTransparency = loaded?.reducedTransparency ?: false,
            ) {
                // The lock screen is drawn above GlassDialog overlays, and those overlays are not shown at all while the
                // app is not open, so a dialog left open on a screen can neither show health data over the lock screen
                // nor be used before unlocking.
                GlassRoot(
                    overlaysSuppressed = gate != LockGate.Open,
                    foreground = {
                        if (gate == LockGate.Locked) {
                            AppLockOverlay(
                                activity = this@MainActivity,
                                appLockManager = appLockManager,
                                onUnlocked = { ColdStartLock.settled = true },
                                onSignOut = {
                                    launchViewModel.clearAll(cacheDir)
                                    lifecycleScope.launch {
                                        withContext(NonCancellable) {
                                            authRepository.logout()
                                            appLockManager.disableAndClear()
                                        }
                                    }
                                },
                            )
                            // The dispatch keeps running behind the lock; say so without showing who is alerted or
                            // where, and without offering any action until the user unlocks.
                            if (sosBannerMode(gate, sosEvent?.phase) == SosBannerMode.ReadOnly) {
                                LockedSosDispatchBanner(countdown = sosEvent?.phase == SosPhase.COUNTDOWN)
                            }
                        }
                    },
                ) {
                    // Composed for the first time only once the app is open, then kept (with its back stack) while a
                    // later lock covers it, hidden from accessibility services and keyboard focus.
                    var navHostComposed by remember { mutableStateOf(false) }
                    if (gate == LockGate.Open) {
                        SideEffect { navHostComposed = true }
                    }
                    if (gate == LockGate.Open || (navHostComposed && gate == LockGate.Locked)) {
                        Box(
                            Modifier
                                .fillMaxSize()
                                .then(
                                    if (gate == LockGate.Open) {
                                        Modifier
                                    } else {
                                        Modifier
                                            .clearAndSetSemantics {}
                                            .focusProperties { onEnter = { cancelFocusChange() } }
                                            .focusGroup()
                                    },
                                ),
                        ) {
                            // Kept inside the Column (not drawn over the content) so it never covers a top bar.
                            val activeSos = sosBannerMode(gate, sosEvent?.phase) == SosBannerMode.Interactive
                            Column(Modifier.fillMaxSize()) {
                                if (activeSos) {
                                    ActiveSosDispatchBanner(
                                        countdown = sosEvent?.phase == SosPhase.COUNTDOWN,
                                        onClick = { startActivity(SosCountdownActivity.openIntent(this@MainActivity)) },
                                    )
                                }
                                Box(
                                    Modifier
                                        .weight(1f)
                                        .fillMaxWidth()
                                        .then(
                                            if (activeSos) {
                                                Modifier.consumeWindowInsets(WindowInsets.statusBars)
                                            } else {
                                                Modifier
                                            },
                                        ),
                                ) {
                                    // Strictly gate warm-start shortcuts, widgets, breathing cues and shared-image
                                    // dialogs behind LockGate.Open so nothing navigates or vibrates behind AppLockOverlay.
                                    val gatedPendingRoute = if (gate == LockGate.Open) launchState.pendingRoute else null
                                    val gatedBreathingMode = if (gate == LockGate.Open) launchState.pendingBreathingMode else null
                                    val gatedSharedImagePath = if (gate == LockGate.Open) launchState.pendingSharedImagePath else null
                                    AppNavHost(
                                        sessionRepository = sessionRepository,
                                        preferencesRepository = preferencesRepository,
                                        appLockManager = appLockManager,
                                        nutritionTargetRestorer = nutritionTargetRestorer,
                                        profileRepository = profileRepository,
                                        workManager = workManager,
                                        pendingRoute = gatedPendingRoute,
                                        onPendingRouteHandled = launchViewModel::consumePendingWidgetRoute,
                                        pendingBreathingMode = gatedBreathingMode,
                                        onPendingBreathingHandled = launchViewModel::consumePendingBreathing,
                                        pendingSharedImagePath = gatedSharedImagePath,
                                        onConsumeSharedImage = launchViewModel::consumeSharedImagePath,
                                        onDiscardSharedImage = { launchViewModel.discardSharedImage(cacheDir) },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        captureLaunchIntent(intent)
    }

    /**
     * Captures widget/shortcut destinations and trampoline-validated shared images into [MainLaunchViewModel]
     * (`SavedStateHandle`), then immediately strips intent extras so rotation or replays never re-fire them.
     */
    private fun captureLaunchIntent(intent: Intent?) {
        val destination = WidgetIntents.destinationFrom(intent)
        if (destination != null) {
            val prompt = WidgetIntents.promptFrom(intent)
            WidgetIntents.consume(intent)
            launchViewModel.onWidgetIntent(destination, prompt)
        }
        if (intent?.action == IncomingSharedImage.ACTION_HANDLE_SHARED_IMAGE) {
            val sharedPath = intent.getStringExtra(IncomingSharedImage.EXTRA_SHARED_IMAGE_PATH)
            IncomingSharedImage.stripShareExtras(intent)
            if (!sharedPath.isNullOrBlank()) {
                launchViewModel.onSharedImageCaptured(cacheDir, sharedPath)
            }
        } else if (intent?.action == Intent.ACTION_SEND || intent?.hasExtra(Intent.EXTRA_STREAM) == true) {
            IncomingSharedImage.stripShareExtras(intent)
        }
    }
}

data class MainLaunchState(
    val pendingRoute: Any? = null,
    val pendingBreathingMode: BreathingMode? = null,
    val pendingSharedImagePath: String? = null,
) {
    val hasPending: Boolean
        get() = pendingRoute != null || pendingBreathingMode != null || pendingSharedImagePath != null
}

internal fun shouldClearPendingLaunchState(
    wasSignedIn: Boolean,
    signedIn: Boolean?,
    hasPending: Boolean,
): Boolean = signedIn == false && (wasSignedIn || hasPending)

/**
 * Maps a [WidgetIntents.Destination] to its navigation route.
 *
 * - [WidgetIntents.Destination.BREATHING] returns `null` because it triggers `pendingBreathingMode` on singleton
 *   [HomeRoute] without changing `HomeRoute`'s type (`[RT#6]`).
 * - [WidgetIntents.Destination.SAFETY] opens [SafetyRoute] safely and NEVER starts the 5-second SOS countdown.
 */
internal fun resolveWidgetRoute(
    destination: WidgetIntents.Destination,
    chatPrompt: String? = null,
): Any? = when (destination) {
    WidgetIntents.Destination.CHAT -> ChatRoute(prompt = chatPrompt)
    WidgetIntents.Destination.MEDS -> MedsRoute
    WidgetIntents.Destination.HOME, WidgetIntents.Destination.COACH -> HomeRoute
    WidgetIntents.Destination.MEAL_SNAP -> SnapDestination()
    WidgetIntents.Destination.PPG -> PpgRoute(source = null)
    WidgetIntents.Destination.SAFETY -> SafetyRoute
    WidgetIntents.Destination.BREATHING -> null
}

/**
 * Activity-scoped launch queue backed by [SavedStateHandle] so pending shortcuts, widget targets, breathing sheets
 * and validated share paths survive configuration changes and stay safely gated behind `LockGate.Open`.
 */
@HiltViewModel
class MainLaunchViewModel @Inject constructor(
    private val savedStateHandle: SavedStateHandle,
) : ViewModel() {

    val state: StateFlow<MainLaunchState> = combine(
        savedStateHandle.getStateFlow<String?>(KEY_WIDGET_DESTINATION, null),
        savedStateHandle.getStateFlow<String?>(KEY_CHAT_PROMPT, null),
        savedStateHandle.getStateFlow<String?>(KEY_BREATHING_MODE, null),
        savedStateHandle.getStateFlow<String?>(KEY_SHARED_IMAGE_PATH, null),
    ) { destWire, chatPrompt, breathingWire, sharedPath ->
        val dest = WidgetIntents.Destination.fromWire(destWire)
        MainLaunchState(
            pendingRoute = dest?.let { resolveWidgetRoute(it, chatPrompt) },
            pendingBreathingMode = BreathingMode.fromWire(breathingWire),
            pendingSharedImagePath = sharedPath,
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, MainLaunchState())

    fun onWidgetIntent(destination: WidgetIntents.Destination, chatPrompt: String?) {
        if (destination == WidgetIntents.Destination.BREATHING) {
            savedStateHandle[KEY_WIDGET_DESTINATION] = null
            savedStateHandle[KEY_CHAT_PROMPT] = null
            savedStateHandle[KEY_BREATHING_MODE] = BreathingMode.CALM_478.wire
        } else {
            savedStateHandle[KEY_BREATHING_MODE] = null
            savedStateHandle[KEY_WIDGET_DESTINATION] = destination.wire
            savedStateHandle[KEY_CHAT_PROMPT] = if (destination == WidgetIntents.Destination.CHAT) chatPrompt else null
        }
    }

    fun onSharedImageCaptured(cacheDir: File, path: String) {
        val valid = IncomingSharedImage.resolveExistingManagedShareFile(cacheDir, path) ?: return
        val previous = savedStateHandle.get<String?>(KEY_SHARED_IMAGE_PATH)
        if (!previous.isNullOrBlank() && previous != valid.absolutePath) {
            IncomingSharedImage.deleteTempPath(cacheDir, previous)
        }
        savedStateHandle[KEY_SHARED_IMAGE_PATH] = valid.absolutePath
    }

    fun consumePendingWidgetRoute() {
        savedStateHandle[KEY_WIDGET_DESTINATION] = null
        savedStateHandle[KEY_CHAT_PROMPT] = null
    }

    fun consumePendingBreathing() {
        savedStateHandle[KEY_BREATHING_MODE] = null
    }

    fun consumeSharedImagePath() {
        savedStateHandle[KEY_SHARED_IMAGE_PATH] = null
    }

    fun discardSharedImage(cacheDir: File) {
        val current = savedStateHandle.get<String?>(KEY_SHARED_IMAGE_PATH)
        savedStateHandle[KEY_SHARED_IMAGE_PATH] = null
        if (!current.isNullOrBlank()) {
            IncomingSharedImage.deleteTempPath(cacheDir, current)
        }
    }

    fun clearAll(cacheDir: File) {
        discardSharedImage(cacheDir)
        consumePendingWidgetRoute()
        consumePendingBreathing()
    }

    private companion object {
        const val KEY_WIDGET_DESTINATION = "pending_widget_destination"
        const val KEY_CHAT_PROMPT = "pending_chat_prompt"
        const val KEY_BREATHING_MODE = "pending_breathing_mode"
        const val KEY_SHARED_IMAGE_PATH = "pending_shared_image_path"
    }
}

/** Whether the app content may be shown. */
internal enum class LockGate {
    /** Preferences or session not loaded yet: show nothing but the background (the splash screen stays up). */
    Unknown,

    /** The lock screen covers the app. */
    Locked,

    /** The app is usable. */
    Open,
}

/**
 * Decides the [LockGate]. AppLockManager applies its cold-start lock asynchronously, after its own read of the same
 * preferences, so in a fresh process with app lock on and a signed-in session the app counts as locked until that
 * lock has been observed (or the user unlocked). [coldStartSettled] records that, once per process.
 */
internal fun resolveLockGate(
    prefsLoaded: Boolean,
    lockEnabled: Boolean,
    signedIn: Boolean?,
    isLocked: Boolean,
    coldStartSettled: Boolean,
): LockGate = when {
    !prefsLoaded || signedIn == null -> LockGate.Unknown
    isLocked -> LockGate.Locked
    lockEnabled && signedIn && !coldStartSettled -> LockGate.Locked
    else -> LockGate.Open
}

/**
 * Process-wide: true once the cold-start lock decision has been applied, so later activities trust isLocked. Snapshot
 * state, so setting it (after an unlock) recomposes the gate.
 */
private object ColdStartLock {
    var settled: Boolean by mutableStateOf(false)
}

/**
 * Lock screen: an opaque ambient background (nothing of the app shows through), a frosted glass card with the orb and
 * the explanation, the unlock action and a plain sign-out. It swallows every touch and the back gesture (which sends
 * the app to the background instead of navigating the hidden screens).
 */
@Composable
private fun AppLockOverlay(
    activity: FragmentActivity,
    appLockManager: AppLockManager,
    onUnlocked: () -> Unit,
    onSignOut: () -> Unit,
) {
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var signingOut by remember { mutableStateOf(false) }
    val title = stringResource(R.string.lock_prompt_title)
    val subtitle = stringResource(R.string.lock_prompt_subtitle)
    val noCredentialMessage = stringResource(R.string.lock_no_device_credential)
    var canAuthenticate by remember(activity) { mutableStateOf(appLockManager.canAuthenticate(activity)) }
    LifecycleResumeEffect(appLockManager, activity) {
        val available = appLockManager.canAuthenticate(activity)
        canAuthenticate = available
        if (available && errorMessage == noCredentialMessage) {
            errorMessage = null
        }
        onPauseOrDispose { }
    }

    val triggerUnlock = {
        errorMessage = null
        if (appLockManager.canAuthenticate(activity)) {
            appLockManager.authenticate(
                activity = activity,
                title = title,
                subtitle = subtitle,
                onSuccess = {
                    errorMessage = null
                    onUnlocked()
                },
                onError = { errorMessage = it },
            )
        } else {
            errorMessage = noCredentialMessage
        }
    }

    LaunchedEffect(Unit) {
        triggerUnlock()
    }
    BackHandler { activity.moveTaskToBack(true) }

    Box(
        Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) awaitPointerEvent().changes.forEach { it.consume() }
                }
            },
    ) {
        AmbientBackground(Modifier.fillMaxSize())
        Column(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            BentoCard(
                modifier = Modifier
                    .widthIn(max = 420.dp)
                    .fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    VitalOrb(score = 0.8f, size = 132.dp)
                    Text(
                        text = stringResource(R.string.lock_screen_title),
                        style = MaterialTheme.typography.headlineSmall,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        text = errorMessage ?: stringResource(R.string.lock_screen_subtitle),
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (errorMessage != null) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        textAlign = TextAlign.Center,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }
            if (canAuthenticate) {
                PrimaryButton(
                    text = stringResource(R.string.lock_unlock_action),
                    onClick = triggerUnlock,
                    leadingIcon = Icons.Rounded.Lock,
                    modifier = Modifier
                        .widthIn(max = 420.dp)
                        .fillMaxWidth(),
                )
            }
            // Without a device credential the prompt can never succeed; signing out is the way back in.
            PlainButton(
                text = stringResource(R.string.lock_sign_out_action),
                enabled = !signingOut,
                onClick = {
                    if (!signingOut) {
                        signingOut = true
                        onSignOut()
                    }
                },
            )
        }
    }
}

/** How the app shows a pending (countdown) or running SOS dispatch for the current [LockGate]. */
internal enum class SosBannerMode {
    None,

    /** Full banner above the content, opening the SOS details screen. */
    Interactive,

    /** Status-only banner above the lock screen: no contacts, location or actions. */
    ReadOnly,
}

internal fun sosBannerMode(gate: LockGate, phase: SosPhase?): SosBannerMode = when {
    // The countdown screen lives in its own task that Recents and the launcher cannot reopen, so the banner is the way
    // back to cancel it.
    phase != SosPhase.DISPATCHING && phase != SosPhase.COUNTDOWN -> SosBannerMode.None
    gate == LockGate.Open -> SosBannerMode.Interactive
    gate == LockGate.Locked -> SosBannerMode.ReadOnly
    else -> SosBannerMode.None
}

@Composable
private fun LockedSosDispatchBanner(countdown: Boolean) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.statusBars)
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        GlassBanner(
            title = stringResource(
                if (countdown) R.string.safety_sos_countdown_banner_title else R.string.safety_sos_dispatching_banner_title,
            ),
            message = stringResource(
                if (countdown) R.string.safety_sos_locked_countdown_banner_message else R.string.safety_sos_locked_banner_message,
            ),
            tone = GlassBannerTone.Error,
            icon = Icons.Rounded.Emergency,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun ActiveSosDispatchBanner(countdown: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.statusBars)
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        GlassBanner(
            title = stringResource(
                if (countdown) R.string.safety_sos_countdown_banner_title else R.string.safety_sos_dispatching_banner_title,
            ),
            message = stringResource(
                if (countdown) R.string.safety_sos_countdown_banner_message else R.string.safety_sos_dispatching,
            ),
            tone = GlassBannerTone.Error,
            icon = Icons.Rounded.Emergency,
            actionLabel = stringResource(
                if (countdown) R.string.safety_sos_countdown_banner_action else R.string.safety_sos_dispatching_banner_action,
            ),
            onAction = onClick,
            modifier = Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button, onClick = onClick),
        )
    }
}
