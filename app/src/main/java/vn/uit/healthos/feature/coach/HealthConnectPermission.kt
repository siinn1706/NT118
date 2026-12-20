package vn.uit.healthos.feature.coach

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.health.connect.client.PermissionController

/**
 * Opens the Health Connect dialog for reading sleep, only when the returned function is called. [onResult] runs
 * once the dialog closes, whatever the answer; the resolver then reads sleep if it was allowed.
 */
@Composable
fun rememberSleepPermissionRequest(onResult: () -> Unit): () -> Unit {
    val latest = rememberUpdatedState(onResult)
    val launcher = rememberLauncherForActivityResult(PermissionController.createRequestPermissionResultContract()) {
        latest.value()
    }
    return {
        runCatching { launcher.launch(setOf(SleepScheduleResolver.READ_SLEEP)) }
            .onFailure { latest.value() }
    }
}
