package vn.uit.healthos.navigation

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import vn.uit.healthos.core.designsystem.glass.GlassBackdrops
import vn.uit.healthos.core.designsystem.glass.LocalBottomChromeInset
import vn.uit.healthos.core.designsystem.glass.LocalGlassBackdrops
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Chat
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.Restaurant
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import coil3.compose.AsyncImage
import vn.uit.healthos.core.designsystem.motion.LocalSharedTransitionScope
import vn.uit.healthos.core.designsystem.motion.rememberChromeCollapseState
import vn.uit.healthos.core.designsystem.motion.rememberBackdropToneState
import vn.uit.healthos.core.designsystem.motion.GlassTone
import vn.uit.healthos.core.designsystem.motion.GlassMorphController
import vn.uit.healthos.core.designsystem.glass.LocalGlassColors
import vn.uit.healthos.core.designsystem.theme.LocalReducedMotion
import androidx.compose.ui.graphics.luminance
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.runtime.getValue
import vn.uit.healthos.core.designsystem.theme.observeTouchExploration
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.work.WorkManager
import kotlinx.coroutines.flow.combine
import vn.uit.healthos.R
import vn.uit.healthos.core.data.session.AppLockManager
import vn.uit.healthos.core.data.session.AppPreferencesRepository
import vn.uit.healthos.core.data.session.SessionRepository
import vn.uit.healthos.core.designsystem.component.GlassDialog
import vn.uit.healthos.core.designsystem.component.GlassListRow
import vn.uit.healthos.core.designsystem.component.GlassSnackbarHost
import vn.uit.healthos.core.designsystem.component.LoadingState
import vn.uit.healthos.core.designsystem.glass.ScrollEdge
import vn.uit.healthos.core.designsystem.glass.ScrollEdgeEffect
import vn.uit.healthos.core.ui.IncomingSharedImage
import vn.uit.healthos.feature.auth.authGraph
import vn.uit.healthos.feature.chat.chatGraph
import vn.uit.healthos.feature.coach.breathing.BreathingMode
import vn.uit.healthos.feature.dev.devGraph
import vn.uit.healthos.feature.friends.friendsGraph
import vn.uit.healthos.feature.leaderboard.leaderboardGraph
import vn.uit.healthos.feature.home.HomeNavigation
import vn.uit.healthos.feature.home.homeGraph
import vn.uit.healthos.feature.meals.SnapDestination
import vn.uit.healthos.feature.meals.mealsGraph
import vn.uit.healthos.feature.meds.MedPlanFormDestination
import vn.uit.healthos.feature.meds.RescheduleWorker
import vn.uit.healthos.feature.meds.medsGraph
import java.io.File
import vn.uit.healthos.feature.onboarding.onboardingGraph
import vn.uit.healthos.feature.ppg.ppgGraph
import vn.uit.healthos.feature.profile.EmergencyContactsRoute
import vn.uit.healthos.feature.profile.NutritionTargetRestorer
import vn.uit.healthos.feature.profile.ProfileRepository
import vn.uit.healthos.feature.profile.profileGraph
import vn.uit.healthos.feature.safety.safetyGraph

/** How far above the tab bar the bottom scroll edge effect fades out. */
private val BottomEdgeFade = 24.dp

/** Switching between tabs is a quick crossfade, so a tap on the tab bar shows the tab at once. */
private const val TAB_SWITCH_FADE_MS = 150

/**
 * A screen growing out of a card on a tab, or shrinking back into it, crossfades over about the time its bounds take
 * to settle on the platter springs.
 */
private const val SHARED_SCREEN_FADE_MS = 420

/** Wait after a screen change before the tab bar samples the content behind it (the longest crossfade is 700 ms). */
private const val SCREEN_SETTLE_MS = 750L

/** Every other screen change keeps Navigation's default fade. */
private const val DEFAULT_FADE_MS = 700

/** Pushed screens that grow out of the card that opened them (see [SharedScreens]). */
private val SharedScreenRoutes = listOf(
    LeaderboardRoute::class,
    PpgRoute::class,
    SafetyRoute::class,
    FriendsRoute::class,
    SettingsRoute::class,
)

/**
 * Crossfade length for this screen change. With reduced motion the screens that grow out of a card do not morph, so
 * they take the same short fade as a reduced-motion morph instead of the longer one that accompanies the morph.
 */
private fun AnimatedContentTransitionScope<NavBackStackEntry>.fadeMillis(reducedMotion: Boolean): Int {
    val fromTab = TopLevelDestination.entries.any { initialState.destination.isOn(it) }
    val toTab = TopLevelDestination.entries.any { targetState.destination.isOn(it) }
    val sharedPush = fromTab && SharedScreenRoutes.any { targetState.destination.hasRoute(it) }
    val sharedPop = toTab && SharedScreenRoutes.any { initialState.destination.hasRoute(it) }
    return when {
        fromTab && toTab -> TAB_SWITCH_FADE_MS
        sharedPush || sharedPop -> if (reducedMotion) GlassMorphController.ReducedMotionFadeMs else SHARED_SCREEN_FADE_MS
        else -> DEFAULT_FADE_MS
    }
}

private enum class SessionBootstrapState { LOADING, SIGNED_OUT, NEEDS_ONBOARDING, READY }

/** How an incoming pending route is navigated: tabs save state, pushed screens push directly, children mount parent first. */
internal enum class PendingNavKind {
    TOP_LEVEL_TAB,
    PUSHED_SCREEN,
    MEALS_CHILD,
    MEDS_CHILD,
}

internal fun classifyPendingRoute(target: Any): PendingNavKind = when (target) {
    HomeRoute, MealsRoute, MedsRoute, MeRoute, is ChatRoute -> PendingNavKind.TOP_LEVEL_TAB
    is SnapDestination -> PendingNavKind.MEALS_CHILD
    is MedPlanFormDestination -> PendingNavKind.MEDS_CHILD
    else -> PendingNavKind.PUSHED_SCREEN
}

/**
 * Root navigation. Each feature contributes one `xxxGraph()` call here; features own their screens.
 */
@Composable
fun AppNavHost(
    sessionRepository: SessionRepository,
    preferencesRepository: AppPreferencesRepository,
    appLockManager: AppLockManager,
    nutritionTargetRestorer: NutritionTargetRestorer,
    profileRepository: ProfileRepository,
    workManager: WorkManager,
    modifier: Modifier = Modifier,
    pendingRoute: Any? = null,
    onPendingRouteHandled: () -> Unit = {},
    pendingBreathingMode: BreathingMode? = null,
    onPendingBreathingHandled: () -> Unit = {},
    pendingSharedImagePath: String? = null,
    onConsumeSharedImage: () -> Unit = {},
    onDiscardSharedImage: () -> Unit = {},
) {
    val bootstrapFlow = remember(sessionRepository, preferencesRepository) {
        combine(sessionRepository.isSignedIn, preferencesRepository.onboardingStatus) { signedIn, status ->
            when {
                !signedIn -> SessionBootstrapState.SIGNED_OUT
                status.equals("completed", ignoreCase = true) -> SessionBootstrapState.READY
                status == null -> SessionBootstrapState.READY
                else -> SessionBootstrapState.NEEDS_ONBOARDING
            }
        }
    }
    val bootstrap by bootstrapFlow.collectAsStateWithLifecycle(initialValue = SessionBootstrapState.LOADING)

    if (bootstrap == SessionBootstrapState.LOADING) {
        LoadingState(modifier = modifier)
        return
    }

    val initialDestination: Any = remember {
        when (bootstrap) {
            SessionBootstrapState.SIGNED_OUT -> AuthRoute
            SessionBootstrapState.NEEDS_ONBOARDING -> OnboardingRoute
            else -> HomeRoute
        }
    }

    val navController = rememberNavController()
    val snackbarHostState = remember { SnackbarHostState() }
    val sessionExpiredMessage = stringResource(R.string.error_session_expired)

    LaunchedEffect(sessionRepository) {
        sessionRepository.expired.collect {
            navController.navigate(AuthRoute) {
                popUpTo(0) { inclusive = true }
                launchSingleTop = true
            }
            snackbarHostState.showSnackbar(sessionExpiredMessage)
        }
    }

    // Any sign-out (Settings, the lock screen, a failed refresh) returns to sign-in from wherever the user is.
    LaunchedEffect(sessionRepository) {
        sessionRepository.isSignedIn.collect { signedIn ->
            val current = navController.currentDestination ?: return@collect
            if (!signedIn && current.hierarchy.none { it.hasRoute(AuthRoute::class) }) {
                navController.navigate(AuthRoute) {
                    popUpTo(0) { inclusive = true }
                    launchSingleTop = true
                }
            }
        }
    }

    LaunchedEffect(bootstrap) {
        if (bootstrap == SessionBootstrapState.READY) {
            launch { nutritionTargetRestorer.restoreIfMissing() }
            launch { profileRepository.syncPreferencesFromServer() }
            launch {
                RescheduleWorker.schedulePeriodic(workManager)
                RescheduleWorker.enqueueNow(workManager)
            }
        }
    }

    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = backStackEntry?.destination
    val showBottomBar = TopLevelDestination.entries.any { currentDestination.isOn(it) }

    val navigateRoot: (Any) -> Unit = { target ->
        navController.navigate(target) {
            popUpTo(0) { inclusive = true }
            launchSingleTop = true
        }
    }

    // Opens a tab the way the bottom bar does; a chat with a prompt or shared image is a fresh entry so it is applied.
    val navigateTab: (Any) -> Unit = { target ->
        navController.navigate(target) {
            popUpTo(HomeRoute) { saveState = true }
            launchSingleTop = true
            restoreState = target !is ChatRoute || (target.prompt == null && target.sharedImagePath == null)
        }
    }
    val homeNavigation = remember(navController) {
        HomeNavigation(
            onOpenMe = { navigateTab(MeRoute) },
            onOpenSafety = { navController.navigate(SafetyRoute) },
            onOpenLeaderboard = { navController.navigate(LeaderboardRoute) },
            onOpenMeals = { navigateTab(MealsRoute) },
            onOpenSnap = { navigatePendingRoute(navController, SnapDestination()) },
            onOpenPpg = { source -> navController.navigate(PpgRoute(source = source)) },
            onOpenMeds = { navigateTab(MedsRoute) },
            onOpenChat = { prompt -> navigateTab(ChatRoute(prompt = prompt)) },
        )
    }

    // A widget, shortcut or share target asked for a screen: open it once the session is READY and Home is on stack
    // (MainActivity already gates all three behind LockGate.Open so nothing runs behind AppLockOverlay).
    val homeOnStack = remember(backStackEntry) {
        backStackEntry != null && runCatching { navController.getBackStackEntry(HomeRoute) }.isSuccess
    }
    LaunchedEffect(pendingRoute, bootstrap, homeOnStack) {
        val target = pendingRoute ?: return@LaunchedEffect
        if (bootstrap != SessionBootstrapState.READY || !homeOnStack) return@LaunchedEffect
        navigatePendingRoute(navController, target)
        onPendingRouteHandled()
    }
    val breathingForHomeState = rememberUpdatedState(
        if (bootstrap == SessionBootstrapState.READY && currentDestination?.hasRoute(HomeRoute::class) == true) {
            pendingBreathingMode
        } else {
            null
        },
    )
    val currentOnPendingBreathingHandled by rememberUpdatedState(onPendingBreathingHandled)

    LaunchedEffect(pendingBreathingMode, bootstrap, homeOnStack) {
        if (pendingBreathingMode == null || bootstrap != SessionBootstrapState.READY || !homeOnStack) {
            return@LaunchedEffect
        }
        if (navController.currentDestination?.hasRoute(HomeRoute::class) != true) {
            navigatePendingRoute(navController, HomeRoute)
        }
    }

    val context = LocalContext.current
    val activeShareFile = remember(pendingSharedImagePath, bootstrap, homeOnStack) {
        if (bootstrap == SessionBootstrapState.READY && homeOnStack && !pendingSharedImagePath.isNullOrBlank()) {
            IncomingSharedImage.resolveExistingManagedShareFile(context.cacheDir, pendingSharedImagePath)
        } else {
            null
        }
    }
    LaunchedEffect(pendingSharedImagePath, activeShareFile, bootstrap, homeOnStack) {
        if (bootstrap == SessionBootstrapState.READY &&
            homeOnStack &&
            !pendingSharedImagePath.isNullOrBlank() &&
            activeShareFile == null
        ) {
            onDiscardSharedImage()
        }
    }
    if (activeShareFile != null) {
        SharedImageDestinationDialog(
            imageFile = activeShareFile,
            onSelectMeal = {
                val path = activeShareFile.absolutePath
                onConsumeSharedImage()
                navigatePendingRoute(navController, SnapDestination(sharedImagePath = path))
            },
            onSelectMeds = {
                val path = activeShareFile.absolutePath
                onConsumeSharedImage()
                navigatePendingRoute(navController, MedPlanFormDestination(sharedImagePath = path))
            },
            onSelectChat = {
                val path = activeShareFile.absolutePath
                onConsumeSharedImage()
                navigatePendingRoute(navController, ChatRoute(sharedImagePath = path))
            },
            onDismiss = onDiscardSharedImage,
        )
    }

    val backStackTop = remember(navController) {
        BackStackTop(
            currentEntryId = { navController.currentBackStackEntry?.id },
            previousRoute = { navController.previousBackStackEntry?.destination?.route },
        )
    }

    val glass = LocalGlassBackdrops.current
    val screensLayer = rememberLayerBackdrop()
    val chromeBackdrop: Backdrop? = glass?.let { rememberCombinedBackdrop(it.background, screensLayer) }
    val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val bottomChromeInset = if (showBottomBar) TabBarFootprint + navBarBottom + 8.dp else 0.dp

    val chromeBackdrops = remember(glass, chromeBackdrop) {
        glass?.let { GlassBackdrops(it.background, chromeBackdrop ?: it.chrome) }
    }

    // Tab screens report their scrolling here through nested scroll, so none of them tracks direction itself. The bar
    // expands again whenever the tab changes or a tab screen comes back from a pushed screen.
    // With TalkBack exploring by touch the bar never collapses: swapping the tabs for the capsule mid-scroll would
    // take away the node holding accessibility focus.
    val tabBarCollapse = rememberChromeCollapseState()
    val selectedTab = TopLevelDestination.entries.firstOrNull { currentDestination.isOn(it) }
    val touchExploration by observeTouchExploration()
    SideEffect { tabBarCollapse.enabled = showBottomBar && !touchExploration }
    LaunchedEffect(selectedTab, touchExploration) { tabBarCollapse.expand() }

    // The tab bar turns light or dark with what scrolls beneath it. Scrolling asks for samples through nested scroll;
    // a screen change asks once the crossfade has settled, since the content changed without moving.
    val reducedMotion = LocalReducedMotion.current
    val glassColors = LocalGlassColors.current
    val tabBarTone = rememberBackdropToneState(
        themeTone = if (glassColors.base.luminance() < 0.5f) GlassTone.Dark else GlassTone.Light,
    )
    LaunchedEffect(backStackEntry) {
        delay(SCREEN_SETTLE_MS)
        tabBarTone.requestSample()
    }

    Scaffold(
        modifier = modifier,
        containerColor = Color.Transparent,
        snackbarHost = {
            // Snackbars float above the screens, so they refract them like the tab bar does.
            CompositionLocalProvider(LocalGlassBackdrops provides chromeBackdrops) {
                GlassSnackbarHost(snackbarHostState, modifier = Modifier.padding(bottom = bottomChromeInset))
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize()) {
            // Screens are recorded as a layer so the floating tab bar can refract whatever scrolls beneath it.
            Box(
                Modifier
                    .fillMaxSize()
                    .then(if (glass != null) Modifier.layerBackdrop(screensLayer) else Modifier)
                    .nestedScroll(tabBarCollapse.nestedScrollConnection)
                    .nestedScroll(tabBarTone.nestedScrollConnection),
            ) {
                // Cards on the tabs grow into the screens they open through shared bounds with the NavHost's scopes.
                SharedTransitionLayout {
                    CompositionLocalProvider(
                        LocalBottomChromeInset provides bottomChromeInset,
                        LocalSharedTransitionScope provides this,
                        LocalBackStackTop provides backStackTop,
                    ) {
                        NavHost(
                            navController = navController,
                            startDestination = initialDestination,
                            enterTransition = { fadeIn(tween(fadeMillis(reducedMotion))) },
                            exitTransition = { fadeOut(tween(fadeMillis(reducedMotion))) },
                            modifier = Modifier
                                .padding(
                                    top = padding.calculateTopPadding(),
                                    // Tab screens scroll under the floating bar and pad themselves with LocalBottomChromeInset.
                                    bottom = if (showBottomBar) 0.dp else padding.calculateBottomPadding(),
                                )
                                .consumeWindowInsets(padding),
                        ) {
                            val back: () -> Unit = { navController.popBackStack() }
                            authGraph(
                                navController = navController,
                                onAuthenticatedHome = { navigateRoot(HomeRoute) },
                                onAuthenticatedOnboarding = { navigateRoot(OnboardingRoute) },
                            )
                            onboardingGraph(
                                onCompleted = { navigateRoot(HomeRoute) },
                            )
                            homeGraph(
                                navigation = homeNavigation,
                                pendingBreathingMode = { breathingForHomeState.value },
                                onPendingBreathingHandled = { currentOnPendingBreathingHandled() },
                            )
                            mealsGraph(navController = navController)
                            chatGraph(onOpenSafety = { navController.navigate(SafetyRoute) })
                            medsGraph(navController = navController)
                            profileGraph(
                                navController = navController,
                                appLockManager = appLockManager,
                                onOpenFriends = { navController.navigate(FriendsRoute) },
                                onOpenLeaderboard = { navController.navigate(LeaderboardRoute) },
                                onOpenSafety = { navController.navigate(SafetyRoute) },
                                onOpenPpg = { navController.navigate(PpgRoute()) },
                                onOpenDesignGallery = { navController.navigate(DesignGalleryRoute) },
                                onSignedOut = { navigateRoot(AuthRoute) },
                            )
                            safetyGraph(
                                onBack = back,
                                onEditContacts = { navController.navigate(EmergencyContactsRoute) },
                            )
                            ppgGraph(onBack = back)
                            devGraph(onBack = back)
                            friendsGraph(navController = navController)
                            leaderboardGraph(onBack = back, onOpenSettings = { navController.navigate(SettingsRoute) })
                        }
                    }
                }
            }
            if (showBottomBar) {
                // Scroll edge effect: content scrolling under the tab bar is blurred and faded out behind it. It sits
                // between the screens and the bar, so the bar still refracts the raw content.
                ScrollEdgeEffect(
                    edge = ScrollEdge.Bottom,
                    backdrop = chromeBackdrop,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(bottomChromeInset + BottomEdgeFade),
                )
                CompositionLocalProvider(LocalGlassBackdrops provides chromeBackdrops) {
                    BottomBar(
                        currentDestination = currentDestination,
                        onSelect = { destination ->
                            navController.navigate(destination.route) {
                                // Home is the root of every signed-in stack; the graph's start may be the auth screen.
                                popUpTo(HomeRoute) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                        },
                        modifier = Modifier.align(Alignment.BottomCenter),
                        collapsed = { tabBarCollapse.collapsed },
                        onExpand = tabBarCollapse::expand,
                        tone = tabBarTone,
                    )
                }
            }
        }
    }
}

/**
 * Navigates a pending deep link cleanly:
 * - Top-level tabs switch via `HomeRoute` with `saveState` (only when leaving another tab).
 * - Pushed screens (`PpgRoute`, `SafetyRoute`) pop back to `HomeRoute` first (saving the tab only when leaving one), then
 *   push with `launchSingleTop` and never `restoreState`, so opening one shortcut after another still returns to Home
 *   on Back instead of to the previous shortcut's screen.
 * - Child destinations (`SnapDestination`, `MedPlanFormDestination`) guarantee their parent tab (`MealsRoute` /
 *   `MedsRoute`) is on the back stack before pushing, preventing `getBackStackEntry` crashes (`[RT#6]`).
 */
private fun navigatePendingRoute(navController: NavController, target: Any) {
    val currentOnTab = TopLevelDestination.entries.any { navController.currentDestination.isOn(it) }
    when (classifyPendingRoute(target)) {
        PendingNavKind.TOP_LEVEL_TAB -> {
            val restore = target !is ChatRoute || (target.prompt == null && target.sharedImagePath == null)
            navController.navigate(target) {
                popUpTo(HomeRoute) { saveState = currentOnTab }
                launchSingleTop = true
                restoreState = restore
            }
        }
        PendingNavKind.PUSHED_SCREEN -> {
            navController.navigate(target) {
                popUpTo(HomeRoute) { saveState = currentOnTab }
                launchSingleTop = true
            }
        }
        PendingNavKind.MEALS_CHILD -> {
            ensureParentTabAndPush(
                navController = navController,
                parentTab = MealsRoute,
                childRoute = target,
                currentOnTab = currentOnTab,
            )
        }
        PendingNavKind.MEDS_CHILD -> {
            ensureParentTabAndPush(
                navController = navController,
                parentTab = MedsRoute,
                childRoute = target,
                currentOnTab = currentOnTab,
            )
        }
    }
}

private fun ensureParentTabAndPush(
    navController: NavController,
    parentTab: Any,
    childRoute: Any,
    currentOnTab: Boolean,
) {
    val parentOnStack = runCatching { navController.getBackStackEntry(parentTab) }.isSuccess
    if (!parentOnStack) {
        navController.navigate(parentTab) {
            popUpTo(HomeRoute) { saveState = currentOnTab }
            launchSingleTop = true
            restoreState = false
        }
    } else {
        navController.popBackStack(parentTab, inclusive = false)
    }
    navController.navigate(childRoute) {
        launchSingleTop = true
    }
}

@Composable
private fun SharedImageDestinationDialog(
    imageFile: File,
    onSelectMeal: () -> Unit,
    onSelectMeds: () -> Unit,
    onSelectChat: () -> Unit,
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    GlassDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.share_target_dialog_title),
        message = stringResource(R.string.share_target_dialog_message),
        confirmLabel = stringResource(R.string.action_cancel),
        onConfirm = onDismiss,
    ) {
        AsyncImage(
            model = imageFile,
            contentDescription = stringResource(R.string.share_target_preview_cd),
            contentScale = ContentScale.Crop,
            alignment = Alignment.Center,
            modifier = Modifier
                .padding(top = 4.dp)
                .fillMaxWidth()
                .height(128.dp)
                .clip(RoundedCornerShape(16.dp)),
        )
        Column(modifier = Modifier.fillMaxWidth()) {
            GlassListRow(
                title = stringResource(R.string.share_target_option_meal_title),
                subtitle = stringResource(R.string.share_target_option_meal_subtitle),
                leadingIcon = Icons.Rounded.Restaurant,
                iconBackground = scheme.primary,
                onClick = onSelectMeal,
                divider = true,
            )
            GlassListRow(
                title = stringResource(R.string.share_target_option_meds_title),
                subtitle = stringResource(R.string.share_target_option_meds_subtitle),
                leadingIcon = Icons.Rounded.DocumentScanner,
                iconBackground = scheme.tertiary,
                onClick = onSelectMeds,
                divider = true,
            )
            GlassListRow(
                title = stringResource(R.string.share_target_option_chat_title),
                subtitle = stringResource(R.string.share_target_option_chat_subtitle),
                leadingIcon = Icons.AutoMirrored.Rounded.Chat,
                iconBackground = scheme.secondary,
                onClick = onSelectChat,
                divider = false,
            )
        }
    }
}
