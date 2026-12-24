package vn.uit.healthos.feature.profile

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import vn.uit.healthos.R
import vn.uit.healthos.core.data.session.AppPreferencesRepository
import vn.uit.healthos.core.data.session.STEP_GOAL_RANGE
import vn.uit.healthos.core.data.session.WATER_GOAL_RANGE_ML
import vn.uit.healthos.core.network.ApiResult
import vn.uit.healthos.core.network.toUiText
import vn.uit.healthos.core.ui.UiText
import vn.uit.healthos.feature.onboarding.ActivityLevel
import vn.uit.healthos.feature.onboarding.MAX_TARGET_WEIGHT_KG
import vn.uit.healthos.feature.onboarding.MIN_TARGET_WEIGHT_KG
import java.time.LocalDate
import java.util.Locale
import javax.inject.Inject

/** The editable fields, as typed. Blank step or water goal means "use the default goal". */
data class BodyGoalsForm(
    val weightKg: String = "",
    val heightCm: String = "",
    val targetWeightKg: String = "",
    val stepGoal: String = "",
    val waterGoalMl: String = "",
)

data class BodyGoalsUiState(
    val form: BodyGoalsForm = BodyGoalsForm(),
    /** The values as loaded, so only what changed is sent. */
    val saved: BodyGoalsForm = BodyGoalsForm(),
    val loaded: Boolean = false,
    val loading: Boolean = true,
    val saving: Boolean = false,
    val loadError: UiText? = null,
    val saveError: UiText? = null,
)

sealed interface BodyGoalsEvent {
    data object Saved : BodyGoalsEvent
}

/** The form checked and converted; a null number means the field was left blank. */
data class BodyGoalsValues(
    val weightKg: Double?,
    val heightCm: Double?,
    val targetWeightKg: Double?,
    val stepGoal: Int?,
    val waterGoalMl: Int?,
)

/**
 * Checks every field; returns the first problem as a message, or the converted values. Weight, height and target weight
 * can be changed but not removed, so one that [saved] holds must not be left blank; one never entered may stay blank.
 */
internal fun BodyGoalsForm.validate(saved: BodyGoalsForm = BodyGoalsForm()): Pair<BodyGoalsValues?, Int?> {
    fun number(text: String): Double? = text.trim().replace(',', '.').takeIf { it.isNotEmpty() }?.toDoubleOrNull()
    fun bad(text: String) = text.isNotBlank() && number(text) == null

    if (listOf(weightKg, heightCm, targetWeightKg, stepGoal, waterGoalMl).any(::bad)) {
        return null to R.string.body_goals_error_number
    }
    val weight = number(weightKg)
    val height = number(heightCm)
    val target = number(targetWeightKg)
    val steps = number(stepGoal)
    val water = number(waterGoalMl)
    @StringRes val error = when {
        weight == null && saved.weightKg.isNotBlank() -> R.string.body_goals_error_weight_blank
        height == null && saved.heightCm.isNotBlank() -> R.string.body_goals_error_height_blank
        target == null && saved.targetWeightKg.isNotBlank() -> R.string.body_goals_error_target_blank
        weight != null && weight !in WEIGHT_RANGE_KG -> R.string.body_goals_error_weight
        height != null && height !in HEIGHT_RANGE_CM -> R.string.body_goals_error_height
        target != null && target !in MIN_TARGET_WEIGHT_KG..MAX_TARGET_WEIGHT_KG -> R.string.body_goals_error_target
        steps != null && steps.toInt() !in STEP_GOAL_RANGE -> R.string.body_goals_error_steps
        water != null && water.toInt() !in WATER_GOAL_RANGE_ML -> R.string.body_goals_error_water
        else -> null
    }
    if (error != null) return null to error
    return BodyGoalsValues(weight, height, target, steps?.toInt(), water?.toInt()) to null
}

private val WEIGHT_RANGE_KG = 20.0..300.0
private val HEIGHT_RANGE_CM = 80.0..250.0

private fun Double.asField(): String =
    if (this % 1.0 == 0.0) toLong().toString() else String.format(Locale.ROOT, "%.1f", this)

/**
 * Body metrics and daily goals after onboarding. Weight, height and target weight are saved to the account (and the
 * calorie target is worked out again from them); the step and water goals are this phone's own settings.
 */
@HiltViewModel
class BodyGoalsViewModel @Inject constructor(
    private val profileRepository: ProfileRepository,
    private val preferences: AppPreferencesRepository,
) : ViewModel() {

    private val _state = MutableStateFlow(BodyGoalsUiState())
    val state: StateFlow<BodyGoalsUiState> = _state.asStateFlow()

    private val _events = Channel<BodyGoalsEvent>(Channel.BUFFERED)
    val events: Flow<BodyGoalsEvent> = _events.receiveAsFlow()

    init {
        load()
    }

    fun load() {
        viewModelScope.launch {
            _state.update { it.copy(loading = true, loadError = null) }
            val profile = when (val res = profileRepository.getProfile()) {
                is ApiResult.Success -> res.data
                is ApiResult.Failure -> {
                    _state.update { it.copy(loading = false, loadError = res.error.toUiText()) }
                    return@launch
                }
            }
            val goal = (profileRepository.getHealthGoal() as? ApiResult.Success)?.data
            val prefs = preferences.current()
            val form = BodyGoalsForm(
                weightKg = profile.weightKg?.asField().orEmpty(),
                heightCm = profile.heightCm?.asField().orEmpty(),
                targetWeightKg = goal?.targetWeightKg?.asField().orEmpty(),
                stepGoal = prefs.customStepGoal?.toString().orEmpty(),
                waterGoalMl = prefs.customWaterGoalMl?.toString().orEmpty(),
            )
            _state.update { it.copy(form = form, saved = form, loaded = true, loading = false) }
        }
    }

    fun update(transform: (BodyGoalsForm) -> BodyGoalsForm) {
        _state.update { it.copy(form = transform(it.form), saveError = null) }
    }

    fun save() {
        val current = _state.value
        if (!current.loaded || current.saving) return
        val (values, error) = current.form.validate(saved = current.saved)
        if (values == null) {
            _state.update { it.copy(saveError = UiText.Res(error ?: R.string.body_goals_error_number)) }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(saving = true, saveError = null) }
            val form = current.form
            val saved = current.saved
            val bodyChanged = form.weightKg != saved.weightKg || form.heightCm != saved.heightCm
            if (bodyChanged) {
                val res = profileRepository.updateProfile(
                    UserProfileUpdateBody(weightKg = values.weightKg, heightCm = values.heightCm),
                )
                if (res is ApiResult.Failure) return@launch fail(res.error.toUiText())
            }
            val targetChanged = form.targetWeightKg != saved.targetWeightKg && values.targetWeightKg != null
            if (targetChanged) {
                val res = profileRepository.saveHealthGoal(targetWeightKg = values.targetWeightKg!!)
                if (res is ApiResult.Failure) return@launch fail(res.error.toUiText())
            }
            preferences.setDailyGoals(stepGoal = values.stepGoal, waterGoalMl = values.waterGoalMl)
            if (bodyChanged || targetChanged) recomputeCalorieTarget()
            _state.update { it.copy(saving = false, saved = form) }
            _events.send(BodyGoalsEvent.Saved)
        }
    }

    private fun fail(message: UiText) {
        _state.update { it.copy(saving = false, saveError = message) }
    }

    /** The calorie target depends on weight, height and the goal direction, so it follows their changes. */
    private suspend fun recomputeCalorieTarget() {
        val profile = (profileRepository.getProfile() as? ApiResult.Success)?.data ?: return
        val target = (profileRepository.getHealthGoal() as? ApiResult.Success)?.data?.targetWeightKg
        val prefs = preferences.current()
        val activity = ActivityLevel.entries.firstOrNull { it.key == prefs.activityLevel } ?: ActivityLevel.MODERATE
        val targets = estimateNutritionTargets(
            profile = profile,
            targetWeightKg = target,
            activity = activity,
            today = LocalDate.now(),
        ) ?: return
        preferences.setNutritionTargets(
            dailyCalorieTarget = targets.dailyCalories,
            targetWeightKg = targets.targetWeightKg?.toFloat(),
            activityLevel = targets.activity.key,
            goalDirection = targets.goal.key,
        )
    }
}
