package vn.uit.healthos.feature.profile

import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import kotlinx.serialization.Serializable
import vn.uit.healthos.R
import vn.uit.healthos.core.data.session.AppLockManager
import vn.uit.healthos.navigation.MeRoute
import vn.uit.healthos.navigation.SettingsRoute
import vn.uit.healthos.navigation.SharedBoundsOrigin
import vn.uit.healthos.navigation.SharedBoundsScreen
import vn.uit.healthos.navigation.SharedScreens

/** Emergency-contact editor, opened from the Me screen and from Safety. */
@Serializable
data object EmergencyContactsRoute

/** Weight, height and daily goals, opened from Settings. */
@Serializable
private data object BodyGoalsRoute

@Serializable
private data object ChangePasswordRoute

@Serializable
private data object DeleteAccountRoute

private const val CONTACTS_SAVED_KEY = "emergency_contacts_saved"

/** Runs [onSaved] once after the contact editor saved and popped back to this destination. */
@Composable
fun NavBackStackEntry.OnEmergencyContactsSaved(onSaved: () -> Unit) {
    val saved by savedStateHandle.getStateFlow(CONTACTS_SAVED_KEY, false).collectAsStateWithLifecycle()
    LaunchedEffect(saved) {
        if (saved) {
            savedStateHandle[CONTACTS_SAVED_KEY] = false
            onSaved()
        }
    }
}

fun NavGraphBuilder.profileGraph(
    navController: NavController,
    appLockManager: AppLockManager,
    onOpenFriends: () -> Unit,
    onOpenLeaderboard: () -> Unit,
    onOpenSafety: () -> Unit,
    onOpenPpg: () -> Unit,
    onOpenDesignGallery: () -> Unit,
    onSignedOut: () -> Unit,
) {
    composable<MeRoute> { entry ->
        val viewModel: ProfileViewModel = hiltViewModel()
        val state by viewModel.state.collectAsStateWithLifecycle()

        LaunchedEffect(viewModel) {
            viewModel.events.collect { event ->
                if (event is ProfileEvent.SignedOut) onSignedOut()
            }
        }
        LifecycleResumeEffect(viewModel) {
            viewModel.onVisible()
            onPauseOrDispose { }
        }
        entry.OnEmergencyContactsSaved(viewModel::refresh)

        SharedBoundsOrigin(entry) {
            MeScreen(
                state = state,
                onRefresh = viewModel::refresh,
                onOpenFriends = onOpenFriends,
                onOpenLeaderboard = onOpenLeaderboard,
                onOpenSafety = onOpenSafety,
                onOpenPpg = onOpenPpg,
                onOpenReportExport = viewModel::openReportExport,
                onSelectReportPeriod = viewModel::selectReportPeriod,
                onExportReport = viewModel::exportHealthReport,
                onDismissReportExport = viewModel::dismissReportExport,
                onOpenSettings = { navController.navigate(SettingsRoute) },
                onEditContacts = { navController.navigate(EmergencyContactsRoute) },
                onOpenDesignGallery = onOpenDesignGallery,
                onSignOut = viewModel::signOut,
            )
        }
    }

    composable<SettingsRoute> { entry ->
        val viewModel: ProfileViewModel = hiltViewModel()
        val state by viewModel.state.collectAsStateWithLifecycle()
        val context = LocalContext.current
        var canUseBiometrics by remember(context) { mutableStateOf(appLockManager.canAuthenticate(context)) }
        LifecycleResumeEffect(viewModel, context) {
            canUseBiometrics = appLockManager.canAuthenticate(context)
            viewModel.onVisible()
            onPauseOrDispose { }
        }

        SharedBoundsScreen(entry, SharedScreens.SETTINGS) {
            SettingsScreen(
                state = state,
                canUseBiometrics = canUseBiometrics,
                onThemeModeChange = viewModel::setThemeMode,
                onDynamicColorChange = viewModel::setDynamicColor,
                onAccentChange = viewModel::setAccentPreset,
                onBackgroundStyleChange = viewModel::setBackgroundStyle,
                onReducedTransparencyChange = viewModel::setReducedTransparency,
                onLeaderboardVisibilityChange = viewModel::setLeaderboardVisibility,
                onAppLockChange = viewModel::setAppLockEnabled,
                onOpenBodyGoals = { navController.navigate(BodyGoalsRoute) },
                onChangePassword = { navController.navigate(ChangePasswordRoute) },
                onDeleteAccount = { navController.navigate(DeleteAccountRoute) },
                onBack = { navController.popBackStack() },
            )
        }
    }

    composable<BodyGoalsRoute> {
        val viewModel: BodyGoalsViewModel = hiltViewModel()
        val state by viewModel.state.collectAsStateWithLifecycle()

        val context = LocalContext.current

        LaunchedEffect(viewModel) {
            viewModel.events.collect { event ->
                if (event is BodyGoalsEvent.Saved) {
                    Toast.makeText(context, R.string.body_goals_saved, Toast.LENGTH_SHORT).show()
                    navController.popBackStack()
                }
            }
        }

        BodyGoalsScreen(
            state = state,
            onUpdate = viewModel::update,
            onSave = viewModel::save,
            onRetryLoad = viewModel::load,
            onBack = { navController.popBackStack() },
        )
    }

    composable<ChangePasswordRoute> {
        val viewModel: AccountSecurityViewModel = hiltViewModel()
        val state by viewModel.state.collectAsStateWithLifecycle()
        AccountSecurityEventEffect(viewModel, navController, onSignedOut)
        ChangePasswordScreen(
            state = state,
            onUpdate = viewModel::updatePassword,
            onSubmit = viewModel::changePassword,
            onBack = { navController.popBackStack() },
        )
    }

    composable<DeleteAccountRoute> {
        val viewModel: AccountSecurityViewModel = hiltViewModel()
        val state by viewModel.state.collectAsStateWithLifecycle()
        AccountSecurityEventEffect(viewModel, navController, onSignedOut)
        DeleteAccountScreen(
            state = state,
            onUpdate = viewModel::updateDelete,
            onSubmit = viewModel::deleteAccount,
            onBack = { navController.popBackStack() },
        )
    }

    composable<EmergencyContactsRoute> {
        val viewModel: EmergencyContactsViewModel = hiltViewModel()
        val state by viewModel.state.collectAsStateWithLifecycle()

        LaunchedEffect(viewModel) {
            viewModel.events.collect { event ->
                if (event is EmergencyContactsEvent.Saved) {
                    navController.previousBackStackEntry?.savedStateHandle?.set(CONTACTS_SAVED_KEY, true)
                    navController.popBackStack()
                }
            }
        }

        EmergencyContactsScreen(
            state = state,
            onContactChange = viewModel::updateContact,
            onAddContact = viewModel::addContact,
            onRemoveContact = viewModel::removeContact,
            onSave = viewModel::save,
            onRetryLoad = viewModel::load,
            onBack = { navController.popBackStack() },
        )
    }
}

@Composable
private fun AccountSecurityEventEffect(
    viewModel: AccountSecurityViewModel,
    navController: NavController,
    onSignedOut: () -> Unit,
) {
    val context = LocalContext.current
    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                AccountSecurityEvent.PasswordChanged -> {
                    Toast.makeText(context, R.string.account_password_changed, Toast.LENGTH_LONG).show()
                    navController.popBackStack()
                }
                AccountSecurityEvent.AccountDeleted -> {
                    Toast.makeText(context, R.string.account_delete_done, Toast.LENGTH_LONG).show()
                    onSignedOut()
                }
            }
        }
    }
}
