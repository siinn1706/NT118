package vn.uit.healthos.feature.meds

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
import kotlinx.serialization.Serializable
import vn.uit.healthos.navigation.MedsRoute

/** Medication plan form; public so Share Target can push it after placing [MedsRoute] on the back stack. */
@Serializable data class MedPlanFormDestination(val sharedImagePath: String? = null)
@Serializable private data class MedDetailDestination(val planId: String)
@Serializable private data object MedPlanEditDestination

fun NavGraphBuilder.medsGraph(navController: NavController) {
    composable<MedsRoute> { entry ->
        val viewModel: MedsViewModel = hiltViewModel(entry)
        val state by viewModel.state.collectAsStateWithLifecycle()
        MedsEventEffect(viewModel, navController)
        LifecycleResumeEffect(viewModel) {
            viewModel.onVisible()
            onPauseOrDispose { }
        }
        MedsScreen(
            state = state,
            onRefresh = viewModel::refresh,
            onAddPlan = {
                viewModel.startNewPlan()
                navController.navigate(MedPlanFormDestination())
            },
            onOpenPlan = { planId -> navController.navigate(MedDetailDestination(planId)) },
            onMarkDone = viewModel::markDoseDone,
            onSkipDose = viewModel::skipDose,
            onSnoozeDose = viewModel::snoozeDose,
            onDeleteReminder = viewModel::deleteReminder,
        )
    }

    composable<MedPlanFormDestination> { entry ->
        val route = entry.toRoute<MedPlanFormDestination>()
        val viewModel = sharedMedsViewModel(navController, entry)
        val state by viewModel.state.collectAsStateWithLifecycle()
        val context = LocalContext.current
        MedsEventEffect(viewModel, navController)
        var lastHandledSharedPath by rememberSaveable(entry.id) { mutableStateOf<String?>(null) }
        LaunchedEffect(route.sharedImagePath, lastHandledSharedPath) {
            val path = route.sharedImagePath
            if (!path.isNullOrBlank() && lastHandledSharedPath != path) {
                lastHandledSharedPath = path
                viewModel.startNewPlan()
                viewModel.scanSharedImage(context, path)
            }
        }
        MedPlanFormScreen(
            state = state,
            onUpdateForm = viewModel::updateForm,
            onAddDoseTime = viewModel::addDoseTime,
            onRemoveDoseTime = viewModel::removeDoseTime,
            onOpenScanSheet = viewModel::openScanSheet,
            onDismissScanSheet = viewModel::dismissScanSheet,
            onScanImageUri = viewModel::scanUri,
            onDismissScanBanner = viewModel::dismissScanReviewBanner,
            onSubmit = viewModel::submitPlan,
            onBack = { navController.popBackStack() },
        )
    }

    composable<MedPlanEditDestination> { entry ->
        val viewModel = sharedMedsViewModel(navController, entry)
        val state by viewModel.state.collectAsStateWithLifecycle()
        MedsEventEffect(viewModel, navController)
        MedPlanFormScreen(
            state = state,
            onUpdateForm = viewModel::updateForm,
            onAddDoseTime = viewModel::addDoseTime,
            onRemoveDoseTime = viewModel::removeDoseTime,
            onOpenScanSheet = viewModel::openScanSheet,
            onDismissScanSheet = viewModel::dismissScanSheet,
            onScanImageUri = viewModel::scanUri,
            onDismissScanBanner = viewModel::dismissScanReviewBanner,
            onSubmit = viewModel::submitPlan,
            onBack = { navController.popBackStack() },
        )
    }

    composable<MedDetailDestination> { entry ->
        val route = entry.toRoute<MedDetailDestination>()
        val viewModel = sharedMedsViewModel(navController, entry)
        val state by viewModel.state.collectAsStateWithLifecycle()
        MedsEventEffect(viewModel, navController)
        LaunchedEffect(route.planId) {
            viewModel.loadPlanDetail(route.planId)
        }
        MedDetailScreen(
            state = state,
            onRetry = { viewModel.loadPlanDetail(route.planId) },
            onTogglePause = viewModel::togglePauseSelected,
            onRefill = viewModel::refillSelected,
            onDelete = viewModel::deleteSelected,
            onEdit = {
                if (viewModel.startEditPlan()) navController.navigate(MedPlanEditDestination)
            },
            onBack = { navController.popBackStack() },
        )
    }
}

@Composable
private fun sharedMedsViewModel(
    navController: NavController,
    entry: NavBackStackEntry,
): MedsViewModel {
    val parent = remember(entry) { navController.getBackStackEntry(MedsRoute) }
    return hiltViewModel(parent)
}

@Composable
private fun MedsEventEffect(viewModel: MedsViewModel, navController: NavController) {
    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                MedsNavEvent.BackToList -> navController.popBackStack(MedsRoute, inclusive = false)
                MedsNavEvent.BackToDetail -> navController.popBackStack<MedDetailDestination>(inclusive = false)
            }
        }
    }
}
