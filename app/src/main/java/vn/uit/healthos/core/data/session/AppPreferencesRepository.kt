package vn.uit.healthos.core.data.session

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import vn.uit.healthos.core.designsystem.theme.AccentPreset
import vn.uit.healthos.core.designsystem.theme.BackgroundStyle
import vn.uit.healthos.core.designsystem.theme.ThemeMode
import javax.inject.Inject
import javax.inject.Singleton

private val Context.appPreferencesDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "healthos_app_preferences",
)

/** Allowed daily step goals. */
val STEP_GOAL_RANGE = 1_000..50_000

/** Allowed daily water goals, in ml. */
val WATER_GOAL_RANGE_ML = 500..6_000

data class AppPreferences(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val dynamicColor: Boolean = false,
    val appLockEnabled: Boolean = false,
    val onboardingStatus: String? = null,
    val dailyCalorieTarget: Int? = null,
    val targetWeightKg: Float? = null,
    val activityLevel: String? = null,
    val goalDirection: String? = null,
    val stepGoal: Int = 8_000,
    /** The daily step goal the user set in Settings; it wins over the server's default target. */
    val customStepGoal: Int? = null,
    /** The daily water goal in ml the user set in Settings, replacing the weight-based one (hot days still add). */
    val customWaterGoalMl: Int? = null,
    val accentPreset: AccentPreset = AccentPreset.Default,
    val backgroundStyle: BackgroundStyle = BackgroundStyle.Default,
    /** Opaque surfaces instead of see-through glass (in-app counterpart of iOS Reduce Transparency). */
    val reducedTransparency: Boolean = false,
    /** Smart Coach may take bedtime and wake time from this phone's sleep data before falling back to the account. */
    val usePhoneSleepSchedule: Boolean = true,
    /** The in-app master switch for Smart Coach notifications; the per-kind switches are Android channels. */
    val coachNotificationsEnabled: Boolean = true,
    /** Smart Coach may read the next calendar event's category (the title never leaves the phone). */
    val calendarSignalsEnabled: Boolean = true,
)

@Singleton
class AppPreferencesRepository internal constructor(
    private val dataStore: DataStore<Preferences>,
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(context.appPreferencesDataStore)

    val preferences: Flow<AppPreferences> = dataStore.data.map { prefs ->
        AppPreferences(
            themeMode = prefs[KEY_THEME_MODE]
                ?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() }
                ?: ThemeMode.SYSTEM,
            dynamicColor = prefs[KEY_DYNAMIC_COLOR] ?: false,
            appLockEnabled = prefs[KEY_APP_LOCK_ENABLED] ?: false,
            onboardingStatus = prefs[KEY_ONBOARDING_STATUS],
            dailyCalorieTarget = prefs[KEY_DAILY_CALORIE_TARGET],
            targetWeightKg = prefs[KEY_TARGET_WEIGHT_KG],
            activityLevel = prefs[KEY_ACTIVITY_LEVEL],
            goalDirection = prefs[KEY_GOAL_DIRECTION],
            stepGoal = prefs[KEY_STEP_GOAL] ?: 8_000,
            customStepGoal = prefs[KEY_STEP_GOAL],
            customWaterGoalMl = prefs[KEY_WATER_GOAL_ML],
            accentPreset = AccentPreset.fromName(prefs[KEY_ACCENT_PRESET]),
            backgroundStyle = BackgroundStyle.fromName(prefs[KEY_BACKGROUND_STYLE]),
            reducedTransparency = prefs[KEY_REDUCED_TRANSPARENCY] ?: false,
            usePhoneSleepSchedule = prefs[KEY_USE_PHONE_SLEEP] ?: true,
            coachNotificationsEnabled = prefs[KEY_COACH_NOTIFICATIONS] ?: true,
            calendarSignalsEnabled = prefs[KEY_CALENDAR_SIGNALS] ?: true,
        )
    }

    val themeMode: Flow<ThemeMode> = preferences.map { it.themeMode }
    val dynamicColor: Flow<Boolean> = preferences.map { it.dynamicColor }
    val appLockEnabled: Flow<Boolean> = preferences.map { it.appLockEnabled }
    val onboardingStatus: Flow<String?> = preferences.map { it.onboardingStatus }
    val dailyCalorieTarget: Flow<Int?> = preferences.map { it.dailyCalorieTarget }
    val accentPreset: Flow<AccentPreset> = preferences.map { it.accentPreset }
    val backgroundStyle: Flow<BackgroundStyle> = preferences.map { it.backgroundStyle }
    val reducedTransparency: Flow<Boolean> = preferences.map { it.reducedTransparency }

    suspend fun current(): AppPreferences = preferences.first()

    suspend fun setThemeMode(mode: ThemeMode) {
        dataStore.edit { it[KEY_THEME_MODE] = mode.name }
    }

    suspend fun setDynamicColor(enabled: Boolean) {
        dataStore.edit { it[KEY_DYNAMIC_COLOR] = enabled }
    }

    suspend fun setAccentPreset(preset: AccentPreset) {
        dataStore.edit { it[KEY_ACCENT_PRESET] = preset.name }
    }

    suspend fun setBackgroundStyle(style: BackgroundStyle) {
        dataStore.edit { it[KEY_BACKGROUND_STYLE] = style.name }
    }

    suspend fun setReducedTransparency(enabled: Boolean) {
        dataStore.edit { it[KEY_REDUCED_TRANSPARENCY] = enabled }
    }

    suspend fun setUsePhoneSleepSchedule(enabled: Boolean) {
        dataStore.edit { it[KEY_USE_PHONE_SLEEP] = enabled }
    }

    suspend fun setCoachNotificationsEnabled(enabled: Boolean) {
        dataStore.edit { it[KEY_COACH_NOTIFICATIONS] = enabled }
    }

    suspend fun setCalendarSignalsEnabled(enabled: Boolean) {
        dataStore.edit { it[KEY_CALENDAR_SIGNALS] = enabled }
    }

    suspend fun setAppLockEnabled(enabled: Boolean) {
        dataStore.edit { it[KEY_APP_LOCK_ENABLED] = enabled }
    }

    suspend fun setOnboardingStatus(status: String) {
        dataStore.edit { it[KEY_ONBOARDING_STATUS] = status }
    }

    suspend fun setNutritionTargets(
        dailyCalorieTarget: Int,
        targetWeightKg: Float?,
        activityLevel: String,
        goalDirection: String,
    ) {
        dataStore.edit { prefs ->
            prefs[KEY_DAILY_CALORIE_TARGET] = dailyCalorieTarget
            if (targetWeightKg != null) {
                prefs[KEY_TARGET_WEIGHT_KG] = targetWeightKg
            } else {
                prefs.remove(KEY_TARGET_WEIGHT_KG)
            }
            prefs[KEY_ACTIVITY_LEVEL] = activityLevel
            prefs[KEY_GOAL_DIRECTION] = goalDirection
        }
    }

    /** Null goes back to the default goals (server step target, weight- and climate-based water). */
    suspend fun setDailyGoals(stepGoal: Int?, waterGoalMl: Int?) {
        dataStore.edit { prefs ->
            if (stepGoal != null) prefs[KEY_STEP_GOAL] = stepGoal.coerceIn(STEP_GOAL_RANGE) else prefs.remove(KEY_STEP_GOAL)
            if (waterGoalMl != null) {
                prefs[KEY_WATER_GOAL_ML] = waterGoalMl.coerceIn(WATER_GOAL_RANGE_ML)
            } else {
                prefs.remove(KEY_WATER_GOAL_ML)
            }
        }
    }

    /**
     * Clears what only makes sense while signed in. Nutrition targets stay: they belong to [localDataOwner]
     * and are dropped by [clearNutritionTargets] only when a different account signs in.
     */
    suspend fun clearSessionScoped() {
        dataStore.edit { it.remove(KEY_ONBOARDING_STATUS) }
    }

    suspend fun clearNutritionTargets() {
        dataStore.edit { prefs ->
            prefs.remove(KEY_DAILY_CALORIE_TARGET)
            prefs.remove(KEY_TARGET_WEIGHT_KG)
            prefs.remove(KEY_ACTIVITY_LEVEL)
            prefs.remove(KEY_GOAL_DIRECTION)
        }
    }

    /**
     * Resets account-owned UI, step-goal, app-lock, and Smart Coach preferences to defaults when a different account
     * signs in, so the previous user's appearance, step target, biometric lock, or coach privacy choices never carry
     * over.
     */
    suspend fun resetForAccountSwitch() {
        dataStore.edit { prefs ->
            prefs.remove(KEY_APP_LOCK_ENABLED)
            prefs.remove(KEY_THEME_MODE)
            prefs.remove(KEY_ACCENT_PRESET)
            prefs.remove(KEY_BACKGROUND_STYLE)
            prefs.remove(KEY_DYNAMIC_COLOR)
            prefs.remove(KEY_REDUCED_TRANSPARENCY)
            prefs.remove(KEY_STEP_GOAL)
            prefs.remove(KEY_WATER_GOAL_ML)
            prefs.remove(KEY_USE_PHONE_SLEEP)
            prefs.remove(KEY_COACH_NOTIFICATIONS)
            prefs.remove(KEY_CALENDAR_SIGNALS)
        }
    }

    /** User id that the on-device data (caches, outbox, targets, alarms) belongs to. */
    suspend fun localDataOwner(): String? = dataStore.data.first()[KEY_LOCAL_DATA_OWNER]

    suspend fun setLocalDataOwner(userId: String) {
        dataStore.edit { it[KEY_LOCAL_DATA_OWNER] = userId }
    }

    private companion object {
        val KEY_THEME_MODE = stringPreferencesKey("theme_mode")
        val KEY_DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color")
        val KEY_APP_LOCK_ENABLED = booleanPreferencesKey("app_lock_enabled")
        val KEY_ONBOARDING_STATUS = stringPreferencesKey("onboarding_status")
        val KEY_DAILY_CALORIE_TARGET = intPreferencesKey("daily_calorie_target")
        val KEY_TARGET_WEIGHT_KG = floatPreferencesKey("target_weight_kg")
        val KEY_ACTIVITY_LEVEL = stringPreferencesKey("activity_level")
        val KEY_GOAL_DIRECTION = stringPreferencesKey("goal_direction")
        val KEY_STEP_GOAL = intPreferencesKey("step_goal")
        val KEY_WATER_GOAL_ML = intPreferencesKey("water_goal_ml")
        val KEY_LOCAL_DATA_OWNER = stringPreferencesKey("local_data_owner")
        val KEY_ACCENT_PRESET = stringPreferencesKey("accent_preset")
        val KEY_BACKGROUND_STYLE = stringPreferencesKey("background_style")
        val KEY_REDUCED_TRANSPARENCY = booleanPreferencesKey("reduced_transparency")
        val KEY_USE_PHONE_SLEEP = booleanPreferencesKey("use_phone_sleep_schedule")
        val KEY_COACH_NOTIFICATIONS = booleanPreferencesKey("coach_notifications_enabled")
        val KEY_CALENDAR_SIGNALS = booleanPreferencesKey("calendar_signals_enabled")
    }
}
