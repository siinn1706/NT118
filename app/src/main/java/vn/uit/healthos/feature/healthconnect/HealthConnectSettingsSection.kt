package vn.uit.healthos.feature.healthconnect

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.HealthAndSafety
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import vn.uit.healthos.R
import vn.uit.healthos.core.designsystem.component.BentoCard
import vn.uit.healthos.core.designsystem.component.GlassBanner
import vn.uit.healthos.core.designsystem.component.GlassBannerTone
import vn.uit.healthos.core.designsystem.component.GlassListRow
import vn.uit.healthos.core.designsystem.component.GlassSpinner
import vn.uit.healthos.core.designsystem.component.GlassSwitch
import vn.uit.healthos.core.designsystem.component.SectionHeader
import vn.uit.healthos.core.ui.UiText
import vn.uit.healthos.core.ui.asString
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.inject.Inject

data class HealthConnectSettingsUiState(
    val sdkStatus: Int = HealthConnectClient.SDK_UNAVAILABLE,
    val linked: Boolean = false,
    val grantedCount: Int = 0,
    val totalCount: Int = HealthConnectHub.ALL_PERMISSIONS.size,
    val lastSyncTimeLabel: String? = null,
    val syncing: Boolean = false,
    val feedback: UiText? = null,
    val feedbackIsError: Boolean = false,
) {
    val isAvailable: Boolean get() = sdkStatus == HealthConnectClient.SDK_AVAILABLE
    val needsProviderUpdate: Boolean get() = sdkStatus == HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED
}

@HiltViewModel
class HealthConnectSettingsViewModel @Inject constructor(
    private val hub: HealthConnectHub,
) : ViewModel() {

    private val refreshTick = MutableStateFlow(0)
    private val syncing = MutableStateFlow(false)
    private val feedback = MutableStateFlow<Pair<UiText, Boolean>?>(null)

    @OptIn(ExperimentalCoroutinesApi::class)
    val state: StateFlow<HealthConnectSettingsUiState> = combine(
        hub.storedState,
        hub.currentUserId,
        refreshTick,
        syncing,
        feedback,
    ) { stored, userId, _, isSyncing, fb ->
        Inputs(stored = stored, userId = userId, isSyncing = isSyncing, feedback = fb)
    }
        .mapLatest { buildState(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HealthConnectSettingsUiState())

    private data class Inputs(
        val stored: HealthConnectStoredState,
        val userId: String?,
        val isSyncing: Boolean,
        val feedback: Pair<UiText, Boolean>?,
    )

    private suspend fun buildState(inputs: Inputs): HealthConnectSettingsUiState {
        val status = hub.sdkStatus()
        val available = status == HealthConnectClient.SDK_AVAILABLE
        val granted = if (available) hub.grantedPermissions().size else 0
        val linked = available && HealthConnectMerger.isLinkedForCurrentUser(inputs.stored.linkedUserId, inputs.userId)
        val lastSyncLabel = inputs.stored.lastSyncAtMs?.let { ts ->
            TIME_FORMAT.format(Instant.ofEpochMilli(ts).atZone(ZoneId.systemDefault()))
        }
        return HealthConnectSettingsUiState(
            sdkStatus = status,
            linked = linked,
            grantedCount = granted,
            totalCount = HealthConnectHub.ALL_PERMISSIONS.size,
            lastSyncTimeLabel = if (linked) lastSyncLabel else null,
            syncing = inputs.isSyncing,
            feedback = inputs.feedback?.first,
            feedbackIsError = inputs.feedback?.second ?: false,
        )
    }

    fun refreshStatus() {
        refreshTick.update { it + 1 }
    }

    fun onResume() {
        refreshStatus()
        viewModelScope.launch {
            runCatching { hub.syncPermissionsIfChanged() }
            refreshStatus()
        }
    }

    fun dismissFeedback() {
        feedback.value = null
    }

    fun setLinked(enabled: Boolean, requestPermissionsIfNeeded: () -> Unit) {
        viewModelScope.launch {
            feedback.value = null
            val ok = hub.setLinked(enabled)
            refreshStatus()
            if (!ok || !enabled) return@launch
            val granted = hub.grantedPermissions()
            if (granted.size < HealthConnectHub.ALL_PERMISSIONS.size) {
                requestPermissionsIfNeeded()
            } else {
                syncNow()
            }
        }
    }

    fun onPermissionResult() {
        viewModelScope.launch {
            refreshStatus()
            if (hub.isLinkedForCurrentUser()) {
                syncNow()
            }
        }
    }

    fun syncNow() {
        if (syncing.value) return
        viewModelScope.launch {
            syncing.value = true
            feedback.value = null
            try {
                when (hub.syncNow()) {
                    is HealthConnectSyncOutcome.Synced -> {
                        feedback.value = UiText.Res(R.string.hc_settings_sync_success) to false
                    }
                    HealthConnectSyncOutcome.Skipped -> {
                        feedback.value = UiText.Res(R.string.hc_settings_sync_skipped) to false
                    }
                    HealthConnectSyncOutcome.Failed -> {
                        feedback.value = UiText.Res(R.string.hc_settings_sync_failed) to true
                    }
                }
            } finally {
                syncing.value = false
                refreshStatus()
            }
        }
    }

    private companion object {
        val TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm, dd/MM")
    }
}

/** Compact Health Connect card inside SettingsScreen (zero extra tabs or screens). */
@Composable
fun HealthConnectSettingsSection(
    viewModel: HealthConnectSettingsViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current

    LifecycleResumeEffect(viewModel) {
        viewModel.onResume()
        onPauseOrDispose { }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        PermissionController.createRequestPermissionResultContract(),
    ) {
        viewModel.onPermissionResult()
    }

    val launchPermissions = {
        runCatching { permissionLauncher.launch(HealthConnectHub.ALL_PERMISSIONS) }
            .onFailure { openHealthConnectSettings(context) }
        Unit
    }

    SectionHeader(title = stringResource(R.string.hc_settings_section))

    if (!state.isAvailable) {
        BentoCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(vertical = 4.dp)) {
            GlassListRow(
                title = stringResource(R.string.hc_settings_unavailable_title),
                subtitle = stringResource(
                    if (state.needsProviderUpdate) {
                        R.string.hc_settings_update_required_subtitle
                    } else {
                        R.string.hc_settings_unavailable_subtitle
                    },
                ),
                leadingIcon = Icons.Rounded.HealthAndSafety,
                iconBackground = MaterialTheme.colorScheme.secondary,
            )
        }
        return
    }

    BentoCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(vertical = 4.dp)) {
        GlassListRow(
            title = stringResource(R.string.hc_settings_link_title),
            subtitle = stringResource(R.string.hc_settings_link_subtitle),
            leadingIcon = Icons.Rounded.Link,
            iconBackground = MaterialTheme.colorScheme.primary,
            trailing = { GlassSwitch(checked = state.linked, onCheckedChange = null) },
            onClick = { viewModel.setLinked(!state.linked, requestPermissionsIfNeeded = launchPermissions) },
            toggled = state.linked,
            divider = true,
        )

        GlassListRow(
            title = stringResource(R.string.hc_settings_permissions_title),
            subtitle = stringResource(
                if (state.grantedCount < state.totalCount) {
                    R.string.hc_settings_permissions_grant_subtitle
                } else {
                    R.string.hc_settings_permissions_manage_subtitle
                },
            ),
            leadingIcon = Icons.Rounded.VerifiedUser,
            iconBackground = MaterialTheme.colorScheme.primary,
            value = stringResource(R.string.hc_settings_permissions_count, state.grantedCount, state.totalCount),
            onClick = {
                if (state.grantedCount < state.totalCount) {
                    launchPermissions()
                } else {
                    openHealthConnectSettings(context)
                }
            },
            divider = true,
        )

        val syncSubtitle = when {
            state.syncing -> stringResource(R.string.hc_settings_syncing)
            !state.linked -> stringResource(R.string.hc_settings_sync_disabled_hint)
            state.lastSyncTimeLabel != null -> stringResource(R.string.hc_settings_last_sync, state.lastSyncTimeLabel!!)
            else -> stringResource(R.string.hc_settings_never_synced)
        }
        GlassListRow(
            title = stringResource(R.string.hc_settings_sync_now),
            subtitle = syncSubtitle,
            leadingIcon = Icons.Rounded.Sync,
            iconBackground = MaterialTheme.colorScheme.primary,
            enabled = state.linked && !state.syncing && state.grantedCount > 0,
            trailing = if (state.syncing) {
                { GlassSpinner(size = 20.dp, contentDescription = stringResource(R.string.hc_settings_syncing)) }
            } else {
                null
            },
            onClick = viewModel::syncNow,
        )
    }

    state.feedback?.let { message ->
        GlassBanner(
            message = message.asString(),
            tone = if (state.feedbackIsError) GlassBannerTone.Error else GlassBannerTone.Success,
            onDismiss = viewModel::dismissFeedback,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

private fun openHealthConnectSettings(context: Context) {
    runCatching {
        context.startActivity(
            Intent(HealthConnectClient.ACTION_HEALTH_CONNECT_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }.onFailure {
        runCatching {
            context.startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", context.packageName, null),
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }
}
