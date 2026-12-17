package vn.uit.healthos.feature.coach

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import vn.uit.healthos.R
import vn.uit.healthos.core.designsystem.component.BentoCard
import vn.uit.healthos.core.designsystem.component.GlassDialog
import vn.uit.healthos.core.designsystem.component.GlassListRow
import vn.uit.healthos.core.designsystem.component.GlassSwitch
import vn.uit.healthos.core.designsystem.component.SectionHeader
import java.time.LocalTime
import java.time.format.DateTimeFormatter

private val HHMM: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

private enum class PickerTarget { BEDTIME, WAKE }

/** Settings for the coach: when the user sleeps, whether the calendar and reminders are used. */
@Composable
fun CoachSettingsSection(viewModel: CoachViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var picker by rememberSaveable { mutableStateOf<PickerTarget?>(null) }
    var showCalendarRationale by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(Unit) { viewModel.refreshPermissions() }

    val calendar = rememberCalendarPermissionRequest(viewModel::onCalendarPermissionResult)
    val requestSleep = rememberSleepPermissionRequest(viewModel::onSleepPermissionResult)
    val notificationLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        viewModel.setNotificationsEnabled(granted)
    }

    picker?.let { target ->
        val initial = if (target == PickerTarget.BEDTIME) state.sleepWindow.bedtime else state.sleepWindow.wakeTime
        TimePickerDialog(
            title = stringResource(
                if (target == PickerTarget.BEDTIME) R.string.coach_settings_bedtime else R.string.coach_settings_wake,
            ),
            initial = initial,
            onDismiss = { picker = null },
            onConfirm = { chosen ->
                picker = null
                val window = state.sleepWindow
                val bedtime = if (target == PickerTarget.BEDTIME) chosen else window.bedtime
                val wake = if (target == PickerTarget.WAKE) chosen else window.wakeTime
                viewModel.setSleepSchedule(bedtime.format(HHMM), wake.format(HHMM))
            },
        )
    }
    if (showCalendarRationale) {
        GlassDialog(
            onDismissRequest = { showCalendarRationale = false },
            title = stringResource(R.string.coach_calendar_rationale_title),
            message = stringResource(R.string.coach_calendar_rationale_body),
            confirmLabel = stringResource(R.string.coach_calendar_rationale_continue),
            dismissLabel = stringResource(R.string.coach_picker_cancel),
            onConfirm = {
                showCalendarRationale = false
                calendar.request()
            },
        )
    }

    SectionHeader(title = stringResource(R.string.coach_settings_section))
    BentoCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(vertical = 4.dp)) {
        val sourceLabel = stringResource(
            when (state.sleepWindow.source) {
                SleepSource.PHONE -> R.string.coach_sleep_source_phone
                SleepSource.ACCOUNT -> R.string.coach_sleep_source_account
                SleepSource.DEFAULT -> R.string.coach_sleep_source_default
            },
        )
        GlassListRow(
            title = stringResource(R.string.coach_settings_bedtime),
            subtitle = sourceLabel,
            leadingIcon = Icons.Rounded.Bedtime,
            iconBackground = MaterialTheme.colorScheme.primary,
            value = state.sleepWindow.bedtime.format(HHMM),
            onClick = { picker = PickerTarget.BEDTIME },
            divider = true,
        )
        GlassListRow(
            title = stringResource(R.string.coach_settings_wake),
            subtitle = sourceLabel,
            leadingIcon = Icons.Rounded.WbSunny,
            iconBackground = MaterialTheme.colorScheme.primary,
            value = state.sleepWindow.wakeTime.format(HHMM),
            onClick = { picker = PickerTarget.WAKE },
            divider = state.healthConnectAvailable,
        )
        if (state.healthConnectAvailable) {
            CoachSwitchRow(
                title = stringResource(R.string.coach_settings_use_phone_title),
                subtitle = stringResource(R.string.coach_settings_use_phone_subtitle),
                icon = Icons.Rounded.Sync,
                checked = state.usePhoneSleep,
                onCheckedChange = viewModel::setUsePhoneSleep,
                divider = true,
            )
            if (!state.sleepPermissionGranted) {
                GlassListRow(
                    title = stringResource(R.string.coach_settings_health_connect),
                    subtitle = stringResource(R.string.coach_settings_health_connect_subtitle),
                    leadingIcon = Icons.Rounded.Sync,
                    iconBackground = MaterialTheme.colorScheme.primary,
                    onClick = requestSleep,
                    divider = true,
                )
            }
        }
        CoachSwitchRow(
            title = stringResource(R.string.coach_settings_calendar_title),
            subtitle = stringResource(R.string.coach_settings_calendar_subtitle),
            icon = Icons.Rounded.CalendarMonth,
            checked = state.calendarEnabled,
            onCheckedChange = { on ->
                when {
                    !on -> viewModel.setCalendarEnabled(false)
                    state.calendarPermissionGranted -> viewModel.setCalendarEnabled(true)
                    calendar.permanentlyDenied -> calendar.openAppSettings()
                    else -> showCalendarRationale = true
                }
            },
            divider = true,
        )
        if (!state.calendarPermissionGranted && calendar.permanentlyDenied) {
            GlassListRow(
                title = stringResource(R.string.coach_settings_calendar_blocked),
                subtitle = stringResource(R.string.coach_settings_calendar_blocked_subtitle),
                leadingIcon = Icons.Rounded.Settings,
                iconBackground = MaterialTheme.colorScheme.primary,
                onClick = calendar.openAppSettings,
                divider = true,
            )
        }
        CoachSwitchRow(
            title = stringResource(R.string.coach_settings_notifications_title),
            subtitle = stringResource(R.string.coach_settings_notifications_subtitle),
            icon = Icons.Rounded.Notifications,
            checked = state.notificationsEnabled,
            onCheckedChange = { on ->
                val needsPermission = on && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                    android.content.pm.PackageManager.PERMISSION_GRANTED
                if (needsPermission) {
                    notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    viewModel.setNotificationsEnabled(on)
                }
            },
            divider = true,
        )
        GlassListRow(
            title = stringResource(R.string.coach_settings_channels),
            subtitle = stringResource(R.string.coach_settings_channels_subtitle),
            leadingIcon = Icons.Rounded.Tune,
            iconBackground = MaterialTheme.colorScheme.primary,
            onClick = {
                context.startActivity(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            },
        )
    }
}

@Composable
private fun CoachSwitchRow(
    title: String,
    subtitle: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    divider: Boolean = false,
) {
    GlassListRow(
        title = title,
        subtitle = subtitle,
        leadingIcon = icon,
        iconBackground = MaterialTheme.colorScheme.primary,
        trailing = { GlassSwitch(checked = checked, onCheckedChange = null) },
        onClick = { onCheckedChange(!checked) },
        toggled = checked,
        divider = divider,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TimePickerDialog(
    title: String,
    initial: LocalTime,
    onDismiss: () -> Unit,
    onConfirm: (LocalTime) -> Unit,
) {
    val pickerState = rememberTimePickerState(initialHour = initial.hour, initialMinute = initial.minute, is24Hour = true)
    GlassDialog(
        onDismissRequest = onDismiss,
        title = title,
        confirmLabel = stringResource(R.string.coach_picker_confirm),
        dismissLabel = stringResource(R.string.coach_picker_cancel),
        onConfirm = { onConfirm(LocalTime.of(pickerState.hour, pickerState.minute)) },
    ) {
        Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TimePicker(state = pickerState)
        }
    }
}
