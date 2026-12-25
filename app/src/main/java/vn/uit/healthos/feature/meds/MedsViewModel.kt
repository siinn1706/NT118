package vn.uit.healthos.feature.meds

import android.content.Context
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import vn.uit.healthos.R
import vn.uit.healthos.core.network.ApiResult
import vn.uit.healthos.core.network.toUiText
import vn.uit.healthos.core.ui.CacheFirstLoader
import vn.uit.healthos.core.ui.CacheFirstState
import vn.uit.healthos.core.ui.IncomingSharedImage
import vn.uit.healthos.core.ui.UiText
import vn.uit.healthos.feature.meds.ocr.MedLabelScanResult
import vn.uit.healthos.feature.meds.ocr.MedLabelScanner
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.inject.Inject

@Serializable
data class MedPlanFormState(
    val name: String = "",
    val strength: String = "",
    val form: String = "tablet",
    val instructions: String = "",
    val doseTimes: List<String> = listOf("08:00"),
    val newTimeInput: String = "20:00",
    val startDate: String = LocalDate.now().toString(),
    val endDate: String = "",
    val refillSupplyText: String = "30",
    val notes: String = "",
    /** The plan being edited, or null while creating a new one. */
    val editingPlanId: String? = null,
    /** The dose times the edited plan had when the form opened; dose times are sent only when they change. */
    val originalDoseTimes: List<String> = emptyList(),
)

/** A dose of today's timeline with its time already formatted. */
data class DoseRowUi(val dose: DoseCacheEntity, val timeLabel: String)

/** A plan card: the plan, its adherence percent when known and the days of supply left when a refill is due. */
data class PlanRowUi(val plan: MedicationPlanDto, val adherencePercent: Int?, val refillWarningDays: Int?)

data class MedsUiState(
    val todayDoses: List<DoseRowUi> = emptyList(),
    val plans: List<PlanRowUi> = emptyList(),
    /** Reminders that belong to no plan. */
    val reminders: List<ReminderDto> = emptyList(),
    val deletingReminder: Boolean = false,
    /** Why a reminder could not be deleted. */
    val reminderError: UiText? = null,
    val selectedPlan: MedicationPlanDetailDto? = null,
    /** [selectedPlan] is only the list's summary, shown until its detail arrives; its dose times are not known yet. */
    val selectedPlanIsSummary: Boolean = false,
    val selectedAdherence: AdherenceDto? = null,
    val detailLoading: Boolean = false,
    val detailLoadError: UiText? = null,
    val detailActionError: UiText? = null,
    val form: MedPlanFormState = MedPlanFormState(),
    /** First ever load with no plans cached: placeholders instead of "no plans". */
    val showSkeleton: Boolean = false,
    /** A background refresh over the cached plans is running. */
    val refreshing: Boolean = false,
    val saving: Boolean = false,
    /** Why the list could not load; shown only while there is nothing cached to display. */
    val loadError: UiText? = null,
    /** Validation or save failure for the plan form. */
    val errorMessage: UiText? = null,
    val showScanSheet: Boolean = false,
    val scanningLabel: Boolean = false,
    val scanReviewBannerVisible: Boolean = false,
    val scanError: UiText? = null,
) {
    /** Editing from a summary would show a made-up dose time, and saving it would replace the plan's reminders. */
    val canEditSelectedPlan: Boolean get() = selectedPlan != null && !selectedPlanIsSummary && !saving
}

sealed interface MedsNavEvent {
    data object BackToList : MedsNavEvent

    /** A plan edit was saved: back to that plan's detail. */
    data object BackToDetail : MedsNavEvent
}

@HiltViewModel
class MedsViewModel @Inject constructor(
    private val repository: MedsRepository,
    private val medLabelScanner: MedLabelScanner,
    private val savedStateHandle: SavedStateHandle,
) : ViewModel() {

    // The plan form (often pre-filled from a scanned label whose image is already deleted) survives process death.
    private val _state = MutableStateFlow(
        restoreForm()?.let { (form, banner) -> MedsUiState(form = form, scanReviewBannerVisible = banner) } ?: MedsUiState(),
    )
    val state: StateFlow<MedsUiState> = _state.asStateFlow()

    private val _events = Channel<MedsNavEvent>(Channel.BUFFERED)
    val events: Flow<MedsNavEvent> = _events.receiveAsFlow()

    private val loader = CacheFirstLoader(viewModelScope, repository.cachedPlans, fetch = repository::refreshPlans)
    private var detailJob: Job? = null
    private var scanJob: Job? = null
    private val zone: ZoneId get() = ZoneId.systemDefault()

    init {
        viewModelScope.launch {
            _state.map { it.form to it.scanReviewBannerVisible }.distinctUntilChanged().collect { (form, banner) ->
                savedStateHandle[KEY_FORM] = formJson.encodeToString(MedPlanFormState.serializer(), form)
                savedStateHandle[KEY_SCAN_BANNER] = banner
            }
        }
        viewModelScope.launch {
            combine(repository.observeTodayDoses(), loader.state) { doses, load -> buildList(doses, load) }
                // Formatting times and projecting refills for every row stays off the main thread.
                .flowOn(Dispatchers.Default)
                .collect { lists ->
                    _state.update {
                        it.copy(
                            todayDoses = lists.doses,
                            plans = lists.plans,
                            reminders = lists.reminders,
                            showSkeleton = lists.showSkeleton,
                            refreshing = lists.refreshing,
                            loadError = lists.loadError,
                        )
                    }
                }
        }
    }

    private fun restoreForm(): Pair<MedPlanFormState, Boolean>? {
        val saved = savedStateHandle.get<String>(KEY_FORM) ?: return null
        val form = runCatching { formJson.decodeFromString(MedPlanFormState.serializer(), saved) }.getOrNull() ?: return null
        return form to (savedStateHandle.get<Boolean>(KEY_SCAN_BANNER) ?: false)
    }

    /** The tab became visible: refetch only when the cached plans are missing, changed locally or older than a minute. */
    fun onVisible() = loader.refreshIfStale()

    /** The refresh button. */
    fun refresh() = loader.refresh()

    private fun buildList(doses: List<DoseCacheEntity>, load: CacheFirstState<MedsPlansCache>): MedsLists {
        val nowMs = System.currentTimeMillis()
        val currentZone = zone
        val cache = load.data
        val doseRows = doses.map { dose ->
            DoseRowUi(dose, TIME_FORMAT.format(Instant.ofEpochMilli(dose.snoozedUntilMs ?: dose.scheduledAtMs).atZone(currentZone)))
        }
        val planRows = cache?.plans.orEmpty().map { plan ->
            PlanRowUi(
                plan = plan,
                adherencePercent = cache?.adherence?.get(plan.id),
                refillWarningDays = if (plan.status == "active") {
                    refillWarningDays(plan.refillSupplyUnits, plan.nextRefillEstimatedAt, nowMs)
                } else {
                    null
                },
            )
        }
        return MedsLists(
            doses = doseRows,
            plans = planRows,
            reminders = cache?.reminders.orEmpty(),
            showSkeleton = load.showSkeleton,
            refreshing = load.refreshing,
            loadError = load.error?.takeIf { cache == null && doses.isEmpty() }?.toUiText(),
        )
    }

    private data class MedsLists(
        val doses: List<DoseRowUi>,
        val plans: List<PlanRowUi>,
        val reminders: List<ReminderDto>,
        val showSkeleton: Boolean,
        val refreshing: Boolean,
        val loadError: UiText?,
    )

    fun markDoseDone(dose: DoseCacheEntity) {
        viewModelScope.launch { repository.recordDoseAction(dose, DoseActionReceiver.ACTION_DONE) }
    }

    fun skipDose(dose: DoseCacheEntity) {
        viewModelScope.launch { repository.recordDoseAction(dose, DoseActionReceiver.ACTION_SKIP) }
    }

    fun snoozeDose(dose: DoseCacheEntity) {
        viewModelScope.launch { repository.recordDoseAction(dose, DoseActionReceiver.ACTION_SNOOZE) }
    }

    fun deleteReminder(reminderId: String) {
        if (_state.value.deletingReminder) return
        _state.update { it.copy(deletingReminder = true, reminderError = null) }
        viewModelScope.launch {
            val res = repository.deleteReminder(reminderId)
            _state.update {
                it.copy(deletingReminder = false, reminderError = (res as? ApiResult.Failure)?.error?.toUiText())
            }
        }
    }

    fun loadPlanDetail(planId: String) {
        detailJob?.cancel()
        detailJob = viewModelScope.launch {
            val cachedSummary = _state.value.plans.firstOrNull { it.plan.id == planId }?.plan
            _state.update { it.openingPlan(planId, cachedSummary) }
            when (val detailRes = repository.getPlanDetail(planId)) {
                is ApiResult.Success -> {
                    val adh = (repository.getAdherence(planId) as? ApiResult.Success)?.data
                    _state.update {
                        it.copy(
                            selectedPlan = detailRes.data,
                            selectedPlanIsSummary = false,
                            selectedAdherence = adh ?: it.selectedAdherence,
                            detailLoading = false,
                            detailLoadError = null,
                        )
                    }
                }
                is ApiResult.Failure -> {
                    _state.update {
                        it.copy(
                            detailLoading = false,
                            detailLoadError = detailRes.error.toUiText(),
                        )
                    }
                }
            }
        }
    }

    fun togglePauseSelected() {
        val plan = _state.value.selectedPlan ?: return
        if (_state.value.saving) return
        viewModelScope.launch {
            _state.update { it.copy(saving = true, detailActionError = null) }
            val res = if (plan.status == "paused") {
                repository.resumePlan(plan.id)
            } else {
                repository.pausePlan(plan.id, plan.doses.map { it.reminderId })
            }
            when (res) {
                is ApiResult.Success -> {
                    _state.update { it.copy(saving = false) }
                    loadPlanDetail(plan.id)
                    loader.refresh(userRequested = false)
                }
                is ApiResult.Failure -> {
                    _state.update { it.copy(saving = false, detailActionError = res.error.toUiText()) }
                }
            }
        }
    }

    fun refillSelected(units: Int) {
        val plan = _state.value.selectedPlan ?: return
        if (_state.value.saving) return
        viewModelScope.launch {
            _state.update { it.copy(saving = true, detailActionError = null) }
            when (val res = repository.refillPlan(plan.id, units)) {
                is ApiResult.Success -> {
                    _state.update { it.copy(saving = false) }
                    loadPlanDetail(plan.id)
                    loader.refresh(userRequested = false)
                }
                is ApiResult.Failure -> {
                    _state.update { it.copy(saving = false, detailActionError = res.error.toUiText()) }
                }
            }
        }
    }

    fun deleteSelected() {
        val plan = _state.value.selectedPlan ?: return
        if (_state.value.saving) return
        viewModelScope.launch {
            _state.update { it.copy(saving = true, detailActionError = null) }
            when (val res = repository.deletePlan(plan.id, plan.doses.map { it.reminderId })) {
                is ApiResult.Success -> {
                    _state.update { it.copy(saving = false, selectedPlan = null, detailActionError = null) }
                    loader.refresh(userRequested = false)
                    _events.send(MedsNavEvent.BackToList)
                }
                is ApiResult.Failure -> {
                    _state.update { it.copy(saving = false, detailActionError = res.error.toUiText()) }
                }
            }
        }
    }

    fun updateForm(transform: (MedPlanFormState) -> MedPlanFormState) {
        _state.update { it.copy(form = transform(it.form), errorMessage = null) }
    }

    /**
     * Starts an empty form for a new plan. The form outlives the screen (and process death) until it is saved, so a
     * scan the user backed out of would otherwise pre-fill the next plan they add by hand.
     */
    fun startNewPlan() {
        scanJob?.cancel()
        _state.update { it.withFreshForm() }
    }

    /**
     * Fills the form with the plan on show, to edit it in place (its dose history is kept). Returns false, leaving the
     * form alone, while that plan cannot be edited (see [MedsUiState.canEditSelectedPlan]).
     */
    fun startEditPlan(): Boolean {
        val plan = _state.value.takeIf { it.canEditSelectedPlan }?.selectedPlan ?: return false
        scanJob?.cancel()
        val doseTimes = plan.doses.map { it.time }.distinct().sorted()
        _state.update {
            it.withFreshForm().copy(
                form = MedPlanFormState(
                    name = plan.name,
                    strength = plan.strength.orEmpty(),
                    form = plan.form ?: "tablet",
                    instructions = plan.instructions.orEmpty(),
                    doseTimes = doseTimes.ifEmpty { listOf("08:00") },
                    startDate = plan.startDate,
                    endDate = plan.endDate.orEmpty(),
                    notes = plan.notes.orEmpty(),
                    editingPlanId = plan.id,
                    originalDoseTimes = doseTimes,
                ),
            )
        }
        return true
    }

    fun openScanSheet() {
        _state.update { it.copy(showScanSheet = true, scanError = null) }
    }

    fun dismissScanSheet() {
        scanJob?.cancel()
        _state.update { it.copy(showScanSheet = false, scanningLabel = false, scanError = null) }
    }

    fun dismissScanReviewBanner() {
        _state.update { it.copy(scanReviewBannerVisible = false) }
    }

    /**
     * Scans a medication box, blister pack or prescription photo offline via ML Kit and pre-fills [MedPlanFormState].
     * Never auto-submits the form so the user always reviews extracted values before scheduling exact alarms.
     */
    fun scanUri(uri: Uri) {
        scanUriInternal(uri = uri, cacheDir = null, managedShareFile = null)
    }

    /**
     * Scans a validated shared image (`cacheDir/shared/shared_<uuid>.img`) offline via [MedLabelScanner], pre-filling
     * the plan form without auto-submitting and deleting the isolated temp file in `finally`.
     */
    fun scanSharedImage(context: Context, imagePath: String) {
        val file = IncomingSharedImage.resolveExistingManagedShareFile(context.cacheDir, imagePath)
        if (file == null) {
            _state.update {
                it.copy(
                    scanningLabel = false,
                    scanError = UiText.Res(R.string.meds_ocr_image_unreadable),
                )
            }
            return
        }
        scanUriInternal(uri = Uri.fromFile(file), cacheDir = context.cacheDir, managedShareFile = file)
    }

    private fun scanUriInternal(uri: Uri, cacheDir: File?, managedShareFile: File?) {
        scanJob?.cancel()
        scanJob = viewModelScope.launch {
            _state.update { it.copy(scanningLabel = true, scanError = null, errorMessage = null) }
            val result = try {
                medLabelScanner.scanUri(uri)
            } finally {
                if (cacheDir != null && managedShareFile != null) {
                    withContext(NonCancellable + Dispatchers.IO) {
                        IncomingSharedImage.deleteTempFile(cacheDir, managedShareFile)
                    }
                }
            }
            when (result) {
                is MedLabelScanResult.Success -> {
                    val parsed = result.label
                    _state.update { s ->
                        s.copy(
                            form = s.form.copy(
                                name = parsed.name.ifBlank { s.form.name },
                                strength = parsed.strength.ifBlank { s.form.strength },
                                form = parsed.form,
                                instructions = parsed.instructions.ifBlank { s.form.instructions },
                                doseTimes = parsed.doseTimes.ifEmpty { s.form.doseTimes },
                                refillSupplyText = parsed.supplyUnits?.toString() ?: s.form.refillSupplyText,
                            ),
                            showScanSheet = false,
                            scanningLabel = false,
                            scanReviewBannerVisible = true,
                            scanError = null,
                            errorMessage = null,
                        )
                    }
                }
                MedLabelScanResult.NoTextFound -> {
                    _state.update {
                        it.copy(
                            scanningLabel = false,
                            scanError = UiText.Res(R.string.meds_ocr_no_text),
                        )
                    }
                }
                MedLabelScanResult.ImageUnreadable -> {
                    _state.update {
                        it.copy(
                            scanningLabel = false,
                            scanError = UiText.Res(R.string.meds_ocr_image_unreadable),
                        )
                    }
                }
                MedLabelScanResult.Failed -> {
                    _state.update {
                        it.copy(
                            scanningLabel = false,
                            scanError = UiText.Res(R.string.meds_ocr_failed),
                        )
                    }
                }
            }
        }
    }

    fun addDoseTime() {
        val raw = _state.value.form.newTimeInput.trim()
        if (!TIME_REGEX.matches(raw)) {
            _state.update { it.copy(errorMessage = UiText.Res(R.string.meds_error_time_format)) }
            return
        }
        _state.update { s ->
            when {
                raw in s.form.doseTimes -> s.copy(errorMessage = null)
                s.form.doseTimes.size >= MAX_DOSE_TIMES ->
                    s.copy(errorMessage = UiText.Res(R.string.meds_error_too_many_dose_times))
                else -> s.copy(
                    form = s.form.copy(doseTimes = (s.form.doseTimes + raw).sorted()),
                    errorMessage = null,
                )
            }
        }
    }

    fun removeDoseTime(time: String) {
        _state.update { s ->
            if (s.form.doseTimes.size <= 1) {
                s
            } else {
                s.copy(form = s.form.copy(doseTimes = s.form.doseTimes - time))
            }
        }
    }

    fun submitPlan() {
        val f = _state.value.form
        f.inputError()?.let { message ->
            _state.update { it.copy(errorMessage = UiText.Res(message)) }
            return
        }
        val editingId = f.editingPlanId
        if (editingId != null) {
            submitEdit(editingId, f)
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(saving = true, errorMessage = null) }
            val body = MedicationPlanCreateBody(
                name = f.name.trim(),
                strength = f.strength.trim().ifBlank { null },
                form = f.form,
                instructions = f.instructions.trim().ifBlank { null },
                startDate = f.startDate.trim().ifBlank { null },
                endDate = f.endDate.trim().ifBlank { null },
                tzid = zone.id,
                doseTimes = f.doseTimes,
                repeat = "daily",
                refillSupplyUnits = f.refillSupplyText.toIntOrNull(),
                notes = f.notes.trim().ifBlank { null },
            )
            when (val res = repository.createPlan(body)) {
                is ApiResult.Success -> {
                    _state.update { it.withFreshForm().copy(saving = false) }
                    loader.refresh(userRequested = false)
                    _events.send(MedsNavEvent.BackToList)
                }
                is ApiResult.Failure -> {
                    _state.update { it.copy(saving = false, errorMessage = res.error.toUiText()) }
                }
            }
        }
    }

    private fun submitEdit(planId: String, f: MedPlanFormState) {
        val reminderIds = _state.value.selectedPlan?.takeIf { it.id == planId }?.doses?.map { it.reminderId }.orEmpty()
        viewModelScope.launch {
            _state.update { it.copy(saving = true, errorMessage = null) }
            when (val res = repository.updatePlan(planId, reminderIds, f.toUpdateBody())) {
                is ApiResult.Success -> {
                    _state.update { it.withFreshForm().copy(saving = false) }
                    loadPlanDetail(planId)
                    loader.refresh(userRequested = false)
                    _events.send(MedsNavEvent.BackToDetail)
                }
                is ApiResult.Failure -> {
                    _state.update { it.copy(saving = false, errorMessage = res.error.toUiText()) }
                }
            }
        }
    }

    private companion object {
        val TIME_REGEX = Regex("^([01]\\d|2[0-3]):[0-5]\\d$")
        val TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
        const val KEY_FORM = "meds.planForm"
        const val KEY_SCAN_BANNER = "meds.scanReviewBanner"
        val formJson = Json { ignoreUnknownKeys = true }
    }
}

/**
 * This state while the detail of [planId] loads: a plan already on show stays, another one starts from [summary], the
 * list's copy without dose times.
 */
internal fun MedsUiState.openingPlan(planId: String, summary: MedicationPlanDto?): MedsUiState {
    val switchingPlans = selectedPlan?.id != planId
    return copy(
        selectedPlan = if (switchingPlans) summary?.toDetailStub() else selectedPlan,
        selectedPlanIsSummary = switchingPlans || selectedPlanIsSummary,
        selectedAdherence = if (switchingPlans) null else selectedAdherence,
        detailLoading = true,
        detailLoadError = null,
        detailActionError = null,
    )
}

private fun MedicationPlanDto.toDetailStub(): MedicationPlanDetailDto = MedicationPlanDetailDto(
    id = id,
    name = name,
    strength = strength,
    form = form,
    instructions = instructions,
    startDate = startDate,
    endDate = endDate,
    status = status,
    tzid = tzid,
    refillSupplyUnits = refillSupplyUnits,
    refillCadenceDays = refillCadenceDays,
    nextRefillEstimatedAt = nextRefillEstimatedAt,
    notes = notes,
    doseCount = doseCount,
)

/** This state with an empty plan form and no scan in progress or scan result on show. */
internal fun MedsUiState.withFreshForm(): MedsUiState = copy(
    form = MedPlanFormState(),
    showScanSheet = false,
    scanningLabel = false,
    scanReviewBannerVisible = false,
    scanError = null,
    errorMessage = null,
)

/**
 * The PATCH body for an edited plan. Cleared text fields are sent as "" and a cleared end date as an explicit null, so
 * the server clears them too; dose times are sent only when they changed, since sending them replaces the plan's
 * reminders.
 */
internal fun MedPlanFormState.toUpdateBody(): MedicationPlanUpdateBody = MedicationPlanUpdateBody(
    name = name.trim(),
    strength = strength.trim(),
    form = form,
    instructions = instructions.trim(),
    endDate = endDate.trim().let { if (it.isEmpty()) JsonNull else JsonPrimitive(it) },
    doseTimes = doseTimes.sorted().takeIf { it != originalDoseTimes.sorted() },
    notes = notes.trim(),
)
