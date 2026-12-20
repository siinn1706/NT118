package vn.uit.healthos.feature.coach

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.health.connect.client.HealthConnectClient
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import vn.uit.healthos.core.data.session.AppPreferencesRepository
import vn.uit.healthos.feature.profile.PreferenceSyncStore
import vn.uit.healthos.feature.profile.ProfileRepository
import vn.uit.healthos.feature.profile.SleepScheduleValue
import javax.inject.Inject

data class CoachUiState(
    val nudge: CoachNudge? = null,
    val sleepWindow: SleepWindow = SleepWindow.Default,
    val usePhoneSleep: Boolean = true,
    /** The switch is on and the phone really lets the app read the calendar. */
    val calendarEnabled: Boolean = false,
    val calendarPermissionGranted: Boolean = false,
    val calendarHintDismissed: Boolean = true,
    val notificationsEnabled: Boolean = true,
    val healthConnectAvailable: Boolean = false,
    val sleepPermissionGranted: Boolean = false,
) {
    /** The one-time invitation on the card: shown until the calendar is usable or the user closes it. */
    val showCalendarHint: Boolean get() = !calendarPermissionGranted && !calendarHintDismissed
}

/** State and actions of the Coach card on Home and of the Smart Coach section in Settings. */
@HiltViewModel
class CoachViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val coachRepository: CoachRepository,
    private val preferencesRepository: AppPreferencesRepository,
    private val store: CoachStore,
    private val sleepScheduleResolver: SleepScheduleResolver,
    private val profileRepository: ProfileRepository,
    private val syncStore: PreferenceSyncStore,
    private val trigger: CoachTrigger,
) : ViewModel() {

    private val permissionTick = MutableStateFlow(0)

    @OptIn(ExperimentalCoroutinesApi::class)
    val state: StateFlow<CoachUiState> = combine(
        coachRepository.observeNudge(),
        preferencesRepository.preferences,
        store.dataStore.data.map { it[HINT_DISMISSED_KEY] ?: false },
        syncStore.accountSleepSchedule,
        permissionTick,
    ) { nudge, prefs, dismissed, _, _ -> Inputs(nudge, prefs.usePhoneSleepSchedule, prefs.calendarSignalsEnabled, prefs.coachNotificationsEnabled, dismissed) }
        .mapLatest { build(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CoachUiState())

    private data class Inputs(
        val nudge: CoachNudge?,
        val usePhoneSleep: Boolean,
        val calendarSwitch: Boolean,
        val notifications: Boolean,
        val hintDismissed: Boolean,
    )

    private suspend fun build(inputs: Inputs): CoachUiState {
        val calendarGranted = calendarPermissionGranted()
        val healthConnect = HealthConnectClient.getSdkStatus(context) == HealthConnectClient.SDK_AVAILABLE
        return CoachUiState(
            nudge = inputs.nudge,
            sleepWindow = sleepScheduleResolver.current(),
            usePhoneSleep = inputs.usePhoneSleep,
            calendarEnabled = inputs.calendarSwitch && calendarGranted,
            calendarPermissionGranted = calendarGranted,
            calendarHintDismissed = inputs.hintDismissed,
            notificationsEnabled = inputs.notifications,
            healthConnectAvailable = healthConnect,
            sleepPermissionGranted = healthConnect && sleepScheduleResolver.hasPhoneSleepAccess(),
        )
    }

    private fun calendarPermissionGranted(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    /** Asks for a fresh sentence, e.g. when Home opens. */
    fun onOpened() = trigger.poke()

    /** Re-reads what the system decides (permissions), after the user returns from a dialog or from App info. */
    fun refreshPermissions() = permissionTick.update { it + 1 }

    fun dismissCalendarHint() {
        viewModelScope.launch { store.dataStore.edit { it[HINT_DISMISSED_KEY] = true } }
    }

    /** [granted] is what the system said; the switch follows it, so a refusal turns it back off. */
    fun onCalendarPermissionResult(granted: Boolean) {
        viewModelScope.launch {
            preferencesRepository.setCalendarSignalsEnabled(granted)
            refreshPermissions()
            trigger.poke()
        }
    }

    fun setCalendarEnabled(enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepository.setCalendarSignalsEnabled(enabled)
            trigger.poke()
        }
    }

    fun setUsePhoneSleep(enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepository.setUsePhoneSleepSchedule(enabled)
            if (enabled) {
                sleepScheduleResolver.refreshPhoneEstimate(force = true)
                refreshPermissions()
            }
            trigger.poke()
        }
    }

    fun setNotificationsEnabled(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.setCoachNotificationsEnabled(enabled) }
    }

    /** Saves the bedtime and wake time the user picked to the account. */
    fun setSleepSchedule(bedtime: String, wakeTime: String) {
        viewModelScope.launch {
            profileRepository.setSleepSchedule(SleepScheduleValue(bedtime, wakeTime))
            trigger.poke()
        }
    }

    /** The user answered the Health Connect dialog: read sleep now if allowed, then recompute. */
    fun onSleepPermissionResult() {
        viewModelScope.launch {
            sleepScheduleResolver.refreshPhoneEstimate(force = true)
            refreshPermissions()
            trigger.poke()
        }
    }

    private companion object {
        val HINT_DISMISSED_KEY = booleanPreferencesKey("calendar_hint_dismissed")
    }
}
