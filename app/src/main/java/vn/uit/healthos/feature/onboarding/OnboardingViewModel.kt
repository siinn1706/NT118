package vn.uit.healthos.feature.onboarding

import vn.uit.healthos.core.designsystem.theme.AccentPreset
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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import vn.uit.healthos.core.data.session.AppPreferencesRepository
import vn.uit.healthos.core.network.ApiResult
import vn.uit.healthos.feature.profile.ProfileRepository
import vn.uit.healthos.feature.profile.UserProfileUpdateBody
import java.time.LocalDate
import java.time.Period
import javax.inject.Inject
import vn.uit.healthos.core.network.toUiText
import vn.uit.healthos.core.ui.UiText
import vn.uit.healthos.feature.profile.EmergencyContactInput
import vn.uit.healthos.feature.profile.toContactsOrNull

data class EmergencyContactForm(
    val name: String = "",
    val relationship: String = "",
    val phone: String = "",
    val email: String = "",
)

/** The onboarding steps in order; the last one (accent) is optional and never blocks completion. */
object OnboardingSteps {
    const val BODY = 0
    const val ACTIVITY = 1
    const val GOAL = 2
    const val CONTACTS = 3
    const val APPEARANCE = 4
    const val COUNT = 5
    const val LAST = COUNT - 1

    fun next(step: Int): Int = (step + 1).coerceAtMost(LAST)

    fun previous(step: Int): Int = (step - 1).coerceAtLeast(BODY)

    fun isLast(step: Int): Boolean = step >= LAST
}

data class OnboardingUiState(
    val step: Int = OnboardingSteps.BODY,
    val fullName: String = "",
    val dateOfBirth: String = "",
    val sex: BiologicalSex = BiologicalSex.MALE,
    val heightCm: String = "",
    val weightKg: String = "",
    val bloodType: String = "",
    /** The valid group the server held when onboarding loaded the profile, so un-picking it can clear it. */
    val serverBloodType: String? = null,
    val activityLevel: ActivityLevel = ActivityLevel.MODERATE,
    val goalDirection: GoalDirection = GoalDirection.MAINTAIN,
    val targetWeightKg: String = "",
    val contacts: List<EmergencyContactForm> = listOf(EmergencyContactForm()),
    val accentPreset: AccentPreset = AccentPreset.Default,
    val dynamicColor: Boolean = false,
    val loading: Boolean = false,
    val savingDraft: Boolean = false,
    val errorMessage: UiText? = null,
    val validationError: String? = null,
) {
    val ageYears: Int?
        get() = runCatching {
            val dob = LocalDate.parse(dateOfBirth.trim())
            val years = Period.between(dob, LocalDate.now()).years
            if (years in 5..120) years else null
        }.getOrNull()

    val tdee: TdeeResult?
        get() {
            val h = heightCm.toDoubleOrNull()?.takeIf { it in 50.0..300.0 } ?: return null
            val w = weightKg.toDoubleOrNull()?.takeIf { it in 20.0..500.0 } ?: return null
            val age = ageYears ?: return null
            return TdeeCalculator.calculate(
                sex = sex,
                weightKg = w,
                heightCm = h,
                ageYears = age,
                activity = activityLevel,
                goal = goalDirection,
            )
        }
}

sealed interface OnboardingEvent {
    data object Completed : OnboardingEvent
}

@HiltViewModel
class OnboardingViewModel @Inject constructor(
    private val profileRepository: ProfileRepository,
    private val preferencesRepository: AppPreferencesRepository,
) : ViewModel() {

    private val _state = MutableStateFlow(OnboardingUiState())
    val state: StateFlow<OnboardingUiState> = _state.asStateFlow()

    private val _events = Channel<OnboardingEvent>(Channel.BUFFERED)
    val events: Flow<OnboardingEvent> = _events.receiveAsFlow()

    init {
        loadInitialData()
        viewModelScope.launch {
            preferencesRepository.preferences.collect { prefs ->
                _state.update { it.copy(accentPreset = prefs.accentPreset, dynamicColor = prefs.dynamicColor) }
            }
        }
    }

    private fun loadInitialData() {
        viewModelScope.launch {
            _state.update { it.copy(loading = true) }
            val profile = (profileRepository.getProfile() as? ApiResult.Success)?.data
            if (profile != null) {
                _state.update { s ->
                    s.copy(
                        fullName = profile.fullName ?: profile.displayName,
                        dateOfBirth = profile.dateOfBirth ?: s.dateOfBirth,
                        sex = BiologicalSex.entries.firstOrNull { it.apiValue == profile.gender } ?: s.sex,
                        heightCm = profile.heightCm?.let(::formatDecimalWeight) ?: s.heightCm,
                        weightKg = profile.weightKg?.let(::formatDecimalWeight) ?: s.weightKg,
                        targetWeightKg = prefillTargetWeight(profile.weightKg, s.goalDirection).ifBlank { s.targetWeightKg },
                        bloodType = normalizedBloodType(profile.bloodType.orEmpty()).orEmpty(),
                        serverBloodType = normalizedBloodType(profile.bloodType.orEmpty()),
                        contacts = profile.emergencyContacts?.takeIf { it.isNotEmpty() }?.map {
                            EmergencyContactForm(
                                name = it.name,
                                relationship = it.relationship,
                                phone = it.phone,
                                email = it.email.orEmpty(),
                            )
                        } ?: s.contacts,
                    )
                }
            }
            val draft = (profileRepository.getOnboardingDraft() as? ApiResult.Success)?.data
            if (draft != null) {
                applyDraft(draft.data)
            }
            _state.update { it.copy(loading = false) }
        }
    }

    fun onFullNameChange(v: String) = _state.update { it.copy(fullName = v, validationError = null, errorMessage = null) }
    fun onDateOfBirthChange(v: String) = _state.update { it.copy(dateOfBirth = v, validationError = null, errorMessage = null) }
    fun onSexChange(v: BiologicalSex) = _state.update { it.copy(sex = v) }
    fun onHeightChange(v: String) = _state.update {
        it.copy(heightCm = normalizeDecimalInput(v), validationError = null, errorMessage = null)
    }
    fun onWeightChange(v: String) = _state.update {
        it.copy(weightKg = normalizeDecimalInput(v), validationError = null, errorMessage = null)
    }
    /** Picks one of [BLOOD_TYPES]; picking the selected one again clears it (the field is optional). */
    fun onBloodTypeChange(v: String) = _state.update {
        val picked = normalizedBloodType(v).orEmpty()
        it.copy(bloodType = if (picked == it.bloodType) "" else picked)
    }
    fun onActivityChange(v: ActivityLevel) = _state.update { it.copy(activityLevel = v) }
    fun onGoalDirectionChange(v: GoalDirection) = _state.update {
        it.copy(goalDirection = v, validationError = null, errorMessage = null)
    }
    /** Applies the accent at once (the whole app recolours as a preview) and syncs it like Settings does. */
    fun onAccentChange(preset: AccentPreset) {
        _state.update { it.copy(accentPreset = preset) }
        viewModelScope.launch { profileRepository.setAccentPreset(preset) }
    }

    fun onTargetWeightChange(v: String) = _state.update {
        it.copy(targetWeightKg = normalizeDecimalInput(v), validationError = null, errorMessage = null)
    }

    fun onContactChange(index: Int, updated: EmergencyContactForm) {
        _state.update { s ->
            val list = s.contacts.toMutableList()
            if (index in list.indices) list[index] = updated
            s.copy(contacts = list, validationError = null, errorMessage = null)
        }
    }

    fun addContact() {
        _state.update { s ->
            if (s.contacts.size >= 5) s else s.copy(contacts = s.contacts + EmergencyContactForm())
        }
    }

    fun removeContact(index: Int) {
        _state.update { s ->
            if (s.contacts.size <= 1 || index !in s.contacts.indices) {
                s
            } else {
                s.copy(contacts = s.contacts.toMutableList().apply { removeAt(index) })
            }
        }
    }

    fun previousStep() {
        if (_state.value.loading) return
        _state.update { it.copy(step = OnboardingSteps.previous(it.step), validationError = null, errorMessage = null) }
    }

    fun nextStep() {
        val current = _state.value
        if (current.loading) return
        val error = validateStep(current)
        if (error != null) {
            _state.update { it.copy(validationError = error) }
            return
        }
        val next = OnboardingSteps.next(current.step)
        _state.update {
            // The goal step starts from the weight just entered, clamped to [30, 200] and aligned with the goal.
            val prefilled = it.targetWeightKg.ifBlank {
                prefillTargetWeight(it.weightKg.toDoubleOrNull(), it.goalDirection)
            }
            it.copy(step = next, targetWeightKg = prefilled, validationError = null, errorMessage = null)
        }
        persistDraftAsync()
    }

    fun completeOnboarding() {
        val s = _state.value
        if (s.loading) return
        val error = validateStep(s, OnboardingSteps.BODY)
            ?: validateStep(s, OnboardingSteps.GOAL)
            ?: validateStep(s, OnboardingSteps.CONTACTS)
        if (error != null) {
            _state.update { it.copy(validationError = error) }
            return
        }
        val validContacts = s.contacts.map { it.toInput() }.toContactsOrNull() ?: run {
            _state.update { it.copy(validationError = "CONTACT_INCOMPLETE") }
            return
        }
        val tdee = s.tdee
        val targetWeight = s.targetWeightKg.toDoubleOrNull()?.coerceIn(MIN_TARGET_WEIGHT_KG, MAX_TARGET_WEIGHT_KG)
            ?: s.weightKg.toDoubleOrNull()?.coerceIn(MIN_TARGET_WEIGHT_KG, MAX_TARGET_WEIGHT_KG)

        _state.update { it.copy(loading = true, errorMessage = null, validationError = null) }
        viewModelScope.launch {
            if (targetWeight != null) {
                when (val goalRes = profileRepository.saveHealthGoal(targetWeightKg = targetWeight)) {
                    is ApiResult.Failure -> {
                        _state.update { it.copy(loading = false, errorMessage = goalRes.error.toUiText()) }
                        return@launch
                    }
                    is ApiResult.Success -> Unit
                }
            }
            val profileBody = UserProfileUpdateBody(
                fullName = s.fullName.trim(),
                dateOfBirth = s.dateOfBirth.trim(),
                gender = s.sex.apiValue,
                bloodType = bloodTypeToSend(s.bloodType, s.serverBloodType),
                heightCm = s.heightCm.toDoubleOrNull(),
                weightKg = s.weightKg.toDoubleOrNull(),
                emergencyContacts = validContacts,
                onboardingCompleted = true,
            )
            when (val res = profileRepository.updateProfile(profileBody)) {
                is ApiResult.Failure -> {
                    _state.update { it.copy(loading = false, errorMessage = res.error.toUiText()) }
                    return@launch
                }
                is ApiResult.Success -> Unit
            }

            if (tdee != null) {
                preferencesRepository.setNutritionTargets(
                    dailyCalorieTarget = tdee.targetCalories,
                    targetWeightKg = targetWeight?.toFloat(),
                    activityLevel = s.activityLevel.key,
                    goalDirection = s.goalDirection.key,
                )
            }
            preferencesRepository.setOnboardingStatus("completed")
            profileRepository.deleteOnboardingDraft()
            _state.update { it.copy(loading = false) }
            _events.send(OnboardingEvent.Completed)
        }
    }

    private fun validateStep(s: OnboardingUiState, step: Int = s.step): String? = when (step) {
        OnboardingSteps.BODY -> when {
            s.fullName.isBlank() -> "NAME_REQUIRED"
            s.ageYears == null -> "DOB_INVALID"
            s.heightCm.toDoubleOrNull()?.let { it in 50.0..300.0 } != true -> "HEIGHT_INVALID"
            s.weightKg.toDoubleOrNull()?.let { it in 20.0..500.0 } != true -> "WEIGHT_INVALID"
            else -> null
        }
        OnboardingSteps.GOAL -> validateTargetWeight(
            targetWeightKg = s.targetWeightKg.toDoubleOrNull(),
            currentWeightKg = s.weightKg.toDoubleOrNull(),
            goalDirection = s.goalDirection,
        )
        OnboardingSteps.CONTACTS -> if (s.contacts.map { it.toInput() }.toContactsOrNull() == null) "CONTACT_INCOMPLETE" else null
        else -> null
    }

    private fun persistDraftAsync() {
        val s = _state.value
        val draftJson = buildJsonObject {
            put("step", JsonPrimitive(s.step))
            put("full_name", JsonPrimitive(s.fullName))
            put("date_of_birth", JsonPrimitive(s.dateOfBirth))
            put("gender", JsonPrimitive(s.sex.apiValue))
            put("height_cm", JsonPrimitive(s.heightCm))
            put("weight_kg", JsonPrimitive(s.weightKg))
            put("blood_type", JsonPrimitive(s.bloodType))
            put("activity_level", JsonPrimitive(s.activityLevel.key))
            put("goal_direction", JsonPrimitive(s.goalDirection.key))
            put("target_weight_kg", JsonPrimitive(s.targetWeightKg))
            put(
                "emergency_contacts",
                buildJsonArray {
                    s.contacts.forEach { c ->
                        add(
                            buildJsonObject {
                                put("name", JsonPrimitive(c.name))
                                put("relationship", JsonPrimitive(c.relationship))
                                put("phone", JsonPrimitive(c.phone))
                                put("email", JsonPrimitive(c.email))
                            },
                        )
                    }
                },
            )
        }
        viewModelScope.launch {
            _state.update { it.copy(savingDraft = true) }
            profileRepository.saveOnboardingDraft(draftJson)
            _state.update { it.copy(savingDraft = false) }
        }
    }

    private fun applyDraft(data: JsonObject) {
        _state.update { s -> applyOnboardingDraft(s, data) }
    }
}

internal const val MIN_TARGET_WEIGHT_KG = 30.0
internal const val MAX_TARGET_WEIGHT_KG = 200.0

/**
 * Normalizes locale decimal input: converts `,` to `.`, drops non-digits, and keeps at most one decimal point.
 */
internal fun normalizeDecimalInput(raw: String): String {
    val sb = StringBuilder(raw.length)
    var seenDot = false
    for (c in raw) {
        when {
            c.isDigit() -> sb.append(c)
            (c == '.' || c == ',') && !seenDot -> {
                seenDot = true
                sb.append('.')
            }
        }
    }
    return sb.toString()
}

/** Formats a weight/height value cleanly without a trailing `.0` when it is an exact integer. */
internal fun formatDecimalWeight(value: Double): String =
    if (value % 1.0 == 0.0) value.toInt().toString() else value.toString()

/** Prefills target weight within `[30.0, 200.0]` aligned with [goalDirection]. */
internal fun prefillTargetWeight(weightKg: Double?, goalDirection: GoalDirection): String {
    val w = weightKg ?: return ""
    val suggested = when (goalDirection) {
        GoalDirection.LOSE -> (w - 2.0).coerceIn(MIN_TARGET_WEIGHT_KG, MAX_TARGET_WEIGHT_KG)
        GoalDirection.GAIN -> (w + 2.0).coerceIn(MIN_TARGET_WEIGHT_KG, MAX_TARGET_WEIGHT_KG)
        GoalDirection.MAINTAIN -> w.coerceIn(MIN_TARGET_WEIGHT_KG, MAX_TARGET_WEIGHT_KG)
    }
    return formatDecimalWeight(suggested)
}

/** Validates target weight range `[30.0, 200.0]` and directional consistency with [goalDirection]. */
internal fun validateTargetWeight(
    targetWeightKg: Double?,
    currentWeightKg: Double?,
    goalDirection: GoalDirection,
): String? {
    if (targetWeightKg == null || targetWeightKg !in MIN_TARGET_WEIGHT_KG..MAX_TARGET_WEIGHT_KG) {
        return "TARGET_WEIGHT_INVALID"
    }
    if (currentWeightKg != null) {
        when (goalDirection) {
            GoalDirection.LOSE -> if (targetWeightKg >= currentWeightKg) return "TARGET_WEIGHT_MUST_BE_LOWER"
            GoalDirection.GAIN -> if (targetWeightKg <= currentWeightKg) return "TARGET_WEIGHT_MUST_BE_HIGHER"
            GoalDirection.MAINTAIN -> Unit
        }
    }
    return null
}

/** Applies a persisted onboarding draft JSON object onto [current], including the saved step index. */
internal fun applyOnboardingDraft(current: OnboardingUiState, data: JsonObject): OnboardingUiState {
    val contactsArray: JsonArray? = runCatching { data["emergency_contacts"]?.jsonArray }.getOrNull()
    val restoredContacts = contactsArray?.mapNotNull { el ->
        runCatching {
            val obj = el.jsonObject
            EmergencyContactForm(
                name = obj["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                relationship = obj["relationship"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                phone = obj["phone"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                email = obj["email"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            )
        }.getOrNull()
    }?.takeIf { it.isNotEmpty() }

    val restoredStep = runCatching { data["step"]?.jsonPrimitive?.intOrNull }.getOrNull()
        ?.coerceIn(OnboardingSteps.BODY, OnboardingSteps.LAST)
        ?: current.step

    return current.copy(
        step = restoredStep,
        fullName = data["full_name"]?.jsonPrimitive?.contentOrNull?.ifBlank { null } ?: current.fullName,
        dateOfBirth = data["date_of_birth"]?.jsonPrimitive?.contentOrNull?.ifBlank { null } ?: current.dateOfBirth,
        sex = BiologicalSex.entries.firstOrNull {
            it.apiValue == data["gender"]?.jsonPrimitive?.contentOrNull
        } ?: current.sex,
        heightCm = data["height_cm"]?.jsonPrimitive?.contentOrNull
            ?.let(::normalizeDecimalInput)?.ifBlank { null } ?: current.heightCm,
        weightKg = data["weight_kg"]?.jsonPrimitive?.contentOrNull
            ?.let(::normalizeDecimalInput)?.ifBlank { null } ?: current.weightKg,
        bloodType = data["blood_type"]?.jsonPrimitive?.contentOrNull?.let { normalizedBloodType(it).orEmpty() }
            ?: current.bloodType,
        activityLevel = ActivityLevel.entries.firstOrNull {
            it.key == data["activity_level"]?.jsonPrimitive?.contentOrNull
        } ?: current.activityLevel,
        goalDirection = GoalDirection.entries.firstOrNull {
            it.key == data["goal_direction"]?.jsonPrimitive?.contentOrNull
        } ?: current.goalDirection,
        targetWeightKg = data["target_weight_kg"]?.jsonPrimitive?.contentOrNull
            ?.let(::normalizeDecimalInput)?.ifBlank { null }
            ?: current.targetWeightKg,
        contacts = restoredContacts ?: current.contacts,
    )
}

/** Onboarding shares the contact rules of the contacts editor, so both send the same shape to the server. */
private fun EmergencyContactForm.toInput() = EmergencyContactInput(name, relationship, phone, email)

/** The ABO/Rh groups the server accepts for `blood_type`. */
internal val BLOOD_TYPES = listOf("A+", "A-", "B+", "B-", "AB+", "AB-", "O+", "O-")

/** The canonical group for [raw] (trimmed, upper-cased), or null when it is blank or not one of [BLOOD_TYPES]. */
internal fun normalizedBloodType(raw: String): String? = raw.trim().uppercase().takeIf { it in BLOOD_TYPES }

/**
 * The `blood_type` to send: the picked group; "" (which the server reads as "clear") when the user un-picked the
 * group the server held; otherwise null. The JSON drops nulls (`explicitNulls = false`), so null leaves the stored
 * value alone, including one saved before groups were checked.
 */
internal fun bloodTypeToSend(picked: String, serverBloodType: String?): String? =
    normalizedBloodType(picked) ?: if (serverBloodType != null) "" else null
