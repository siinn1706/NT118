package vn.uit.healthos.feature.home

import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import vn.uit.healthos.feature.coach.breathing.BreathingMode
import vn.uit.healthos.navigation.HomeRoute
import vn.uit.healthos.navigation.SharedBoundsOrigin

fun NavGraphBuilder.homeGraph(
    navigation: HomeNavigation,
    pendingBreathingMode: () -> BreathingMode? = { null },
    onPendingBreathingHandled: () -> Unit = {},
) {
    composable<HomeRoute> { entry ->
        val viewModel: HomeViewModel = hiltViewModel()
        val state by viewModel.state.collectAsStateWithLifecycle()
        LifecycleResumeEffect(viewModel) {
            viewModel.onVisible()
            onPauseOrDispose { }
        }
        val actions = remember(viewModel) {
            HomeActions(
                onRefresh = viewModel::refresh,
                onAddHydrationCup = viewModel::onAddHydrationCup,
                onSelectTrend = viewModel::onSelectTrend,
                onLocationPermissionGranted = viewModel::onLocationPermissionGranted,
                onTriggerStepSync = viewModel::triggerStepSync,
                onMarkDoseTaken = viewModel::onMarkDoseTaken,
                onEditLayout = viewModel::setEditingLayout,
                onToggleTile = viewModel::toggleTile,
                onMoveTile = viewModel::moveTile,
                onResetLayout = viewModel::resetLayout,
            )
        }
        SharedBoundsOrigin(entry) {
            HomeScreen(
                state = state,
                actions = actions,
                navigation = navigation,
                pendingBreathingMode = pendingBreathingMode(),
                onPendingBreathingHandled = onPendingBreathingHandled,
            )
        }
    }
}
