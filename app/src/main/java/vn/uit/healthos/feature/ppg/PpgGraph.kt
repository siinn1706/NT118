package vn.uit.healthos.feature.ppg

import androidx.compose.runtime.getValue
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
import vn.uit.healthos.navigation.PpgRoute
import vn.uit.healthos.navigation.SharedBoundsScreen

fun NavGraphBuilder.ppgGraph(onBack: () -> Unit) {
    composable<PpgRoute> { entry ->
        val viewModel: PpgViewModel = hiltViewModel()
        val state by viewModel.state.collectAsStateWithLifecycle()
        val source = entry.toRoute<PpgRoute>().source

        SharedBoundsScreen(entry, source) {
            PpgScreen(
                state = state,
                onStart = viewModel::startMeasurement,
                onCancel = viewModel::cancelMeasurement,
                onSample = viewModel::onFrameSample,
                onCameraError = viewModel::onCameraError,
                onSave = viewModel::saveResult,
                onBack = onBack,
            )
        }
    }
}
