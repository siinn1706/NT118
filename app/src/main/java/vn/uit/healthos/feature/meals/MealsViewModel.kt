package vn.uit.healthos.feature.meals

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import vn.uit.healthos.R
import vn.uit.healthos.core.data.session.AppPreferencesRepository
import vn.uit.healthos.core.network.ApiResult
import vn.uit.healthos.core.network.toUiText
import vn.uit.healthos.core.time.localDayTicker
import vn.uit.healthos.core.ui.CacheFirstLoader
import vn.uit.healthos.core.ui.IncomingSharedImage
import vn.uit.healthos.core.ui.UiText
import vn.uit.healthos.core.ui.normalizeDecimalInput
import vn.uit.healthos.feature.coach.CoachMomentSelector
import java.io.File
import java.time.LocalTime
import java.time.ZoneId
import javax.inject.Inject
import kotlin.math.roundToInt

data class PortionOptionUi(
    val label: String,
    val calories: Double,
    val multiplier: Double,
)

data class EditableMealItem(
    val id: String,
    val name: String,
    val grams: Double,
    val calories: Double,
    val proteinG: Double = 0.0,
    val carbsG: Double = 0.0,
    val fatG: Double = 0.0,
    val ingredientId: String? = null,
)

data class AnalysisDraftUi(
    val mealId: String?,
    val photoPreview: MealPhotoPreview?,
    val dishName: String,
    val mealType: String = "lunch",
    val caloriesText: String,
    val proteinG: Double = 0.0,
    val carbsG: Double = 0.0,
    val fatG: Double = 0.0,
    val portionOptions: List<PortionOptionUi> = emptyList(),
    val selectedPortionIndex: Int = -1,
    val items: List<EditableMealItem> = emptyList(),
    val warnings: List<String> = emptyList(),
    val rawNutrition: NutritionResultDto? = null,
    // 1.0x base snapshot for drift-free portion scaling.
    val baseCalories: Double = caloriesText.toDoubleOrNull() ?: 0.0,
    val baseProteinG: Double = proteinG,
    val baseCarbsG: Double = carbsG,
    val baseFatG: Double = fatG,
    val baseItems: List<EditableMealItem> = items,
)

/** Pure draft/manual meal scaling helpers so unit tests can verify portion and macro math directly. */
internal object MealDraftMath {

    fun selectPortion(draft: AnalysisDraftUi, index: Int): AnalysisDraftUi {
        val opt = draft.portionOptions.getOrNull(index) ?: return draft
        val mult = opt.multiplier.coerceAtLeast(0.0)
        val scaledItems = draft.baseItems.map { it.scaledBy(mult) }
        return draft.copy(
            selectedPortionIndex = index,
            caloriesText = opt.calories.roundToInt().toString(),
            proteinG = draft.baseProteinG * mult,
            carbsG = draft.baseCarbsG * mult,
            fatG = draft.baseFatG * mult,
            items = scaledItems,
        )
    }

    fun removeDraftItem(draft: AnalysisDraftUi, id: String): AnalysisDraftUi {
        val removed = draft.items.firstOrNull { it.id == id } ?: return draft
        val nextItems = draft.items.filterNot { it.id == id }
        val currentKcal = draft.caloriesText.toDoubleOrNull() ?: draft.items.sumOf { it.calories }
        val nextKcal = if (nextItems.isNotEmpty()) {
            nextItems.sumOf { it.calories }.coerceAtLeast(0.0)
        } else {
            (currentKcal - removed.calories).coerceAtLeast(0.0)
        }
        val nextProtein = (draft.proteinG - removed.proteinG).coerceAtLeast(0.0)
        val nextCarbs = (draft.carbsG - removed.carbsG).coerceAtLeast(0.0)
        val nextFat = (draft.fatG - removed.fatG).coerceAtLeast(0.0)
        val nextPortions = draft.portionOptions.map { it.copy(calories = nextKcal * it.multiplier) }
        return draft.copy(
            items = nextItems,
            selectedPortionIndex = -1,
            caloriesText = nextKcal.roundToInt().toString(),
            proteinG = nextProtein,
            carbsG = nextCarbs,
            fatG = nextFat,
            portionOptions = nextPortions,
            baseCalories = nextKcal,
            baseProteinG = nextProtein,
            baseCarbsG = nextCarbs,
            baseFatG = nextFat,
            baseItems = nextItems,
        )
    }

    fun addDraftItem(draft: AnalysisDraftUi, item: EditableMealItem): AnalysisDraftUi {
        val nextItems = draft.items + item
        val currentKcal = draft.caloriesText.toDoubleOrNull() ?: 0.0
        val nextKcal = (currentKcal + item.calories).coerceAtLeast(0.0)
        val nextProtein = draft.proteinG + item.proteinG
        val nextCarbs = draft.carbsG + item.carbsG
        val nextFat = draft.fatG + item.fatG
        val nextPortions = draft.portionOptions.map { it.copy(calories = nextKcal * it.multiplier) }
        return draft.copy(
            items = nextItems,
            selectedPortionIndex = -1,
            caloriesText = nextKcal.roundToInt().toString(),
            proteinG = nextProtein,
            carbsG = nextCarbs,
            fatG = nextFat,
            portionOptions = nextPortions,
            baseCalories = nextKcal,
            baseProteinG = nextProtein,
            baseCarbsG = nextCarbs,
            baseFatG = nextFat,
            baseItems = nextItems,
        )
    }

    fun scaleItemsToCalories(baseItems: List<EditableMealItem>, targetCalories: Double): List<EditableMealItem> {
        if (baseItems.isEmpty() || targetCalories <= 0.0) return baseItems
        val baseTotal = baseItems.sumOf { it.calories }
        if (baseTotal <= 0.0) return baseItems
        val ratio = targetCalories / baseTotal
        return baseItems.map { it.scaledBy(ratio) }
    }

    fun scaleItemToGrams(item: EditableMealItem, targetGrams: Double): EditableMealItem {
        if (targetGrams <= 0.0 || item.grams <= 0.0) return item
        return item.scaledBy(targetGrams / item.grams).copy(grams = targetGrams)
    }

    /**
     * Applies a user gram edit to [items], scaling from the non-zero [baseItems] snapshot and ignoring
     * empty or `<= 0` intermediate inputs (e.g. typing `"0"` or `"0."` on the way to `"0.5"`).
     * Returns `null` when the input should not mutate item state yet.
     */
    fun updateManualItemGrams(
        items: List<EditableMealItem>,
        baseItems: List<EditableMealItem>,
        id: String,
        gramsText: String,
    ): List<EditableMealItem>? {
        val grams = normalizeDecimalInput(gramsText).toDoubleOrNull() ?: return null
        if (grams <= 0.0) return null
        val baseById = baseItems.associateBy { it.id }
        return items.map { item ->
            if (item.id == id) {
                val source = baseById[id]?.takeIf { it.grams > 0.0 } ?: item
                scaleItemToGrams(source, grams)
            } else {
                item
            }
        }
    }

    private fun EditableMealItem.scaledBy(factor: Double): EditableMealItem = copy(
        grams = grams * factor,
        calories = calories * factor,
        proteinG = proteinG * factor,
        carbsG = carbsG * factor,
        fatG = fatG * factor,
    )
}

data class MealsUiState(
    val todayMeals: List<MealResponseDto> = emptyList(),
    /** Queued offline meals not yet on the server; rows whose meal already synced are left out. */
    val visiblePendingMeals: List<PendingMealEntity> = emptyList(),
    val weeklyCalories: List<CalorieSummaryPointDto> = emptyList(),
    /** Today's synced and pending calories, each meal counted once. */
    val todayTotalCalories: Double = 0.0,
    val calorieTarget: Int = 2_000,
    /** First ever load with nothing cached: placeholders instead of an empty day. */
    val showSkeleton: Boolean = false,
    /** A background refresh over the cached day is running. */
    val refreshing: Boolean = false,
    /** Why the day could not load; set only while there is nothing cached to show. */
    val loadError: UiText? = null,
    /** Manual-entry validation or save failure. */
    val errorMessage: UiText? = null,
    // Snap & Poll
    val capturedPhotoPreview: MealPhotoPreview? = null,
    val analyzing: Boolean = false,
    val analysisError: UiText? = null,
    val analysisDraft: AnalysisDraftUi? = null,
    /** Why saving the analysis draft failed; the draft itself is kept so the edits survive. */
    val draftError: UiText? = null,
    // Manual entry
    val manualName: String = "",
    val manualMealType: String = mealTypeAround(LocalTime.now()),
    /** The user picked [manualMealType]; until then it follows the time of day. */
    val manualMealTypeChosen: Boolean = false,
    val manualCaloriesText: String = "",
    val manualNotes: String = "",
    val manualItems: List<EditableMealItem> = emptyList(),
    val manualBaseItems: List<EditableMealItem> = emptyList(),
    val ingredientQuery: String = "",
    val ingredientResults: List<IngredientDto> = emptyList(),
    /** The query [ingredientResults] answer, so an empty list can read "no match" rather than "not searched yet". */
    val ingredientResultsFor: String? = null,
    val saving: Boolean = false,
    val infoMessage: UiText? = null,
)

sealed interface MealsNavEvent {
    data object ToAnalysisResult : MealsNavEvent
    data object BackToList : MealsNavEvent
}

@HiltViewModel
class MealsViewModel @Inject constructor(
    private val repository: MealsRepository,
    private val preferencesRepository: AppPreferencesRepository,
) : ViewModel() {

    private val _state = MutableStateFlow(MealsUiState())
    val state: StateFlow<MealsUiState> = _state.asStateFlow()

    private val loader = CacheFirstLoader(viewModelScope, repository.cachedWeek, fetch = repository::refreshWeek)
    private val pendingMeals = MutableStateFlow<List<PendingMealEntity>>(emptyList())

    private val _events = Channel<MealsNavEvent>(Channel.BUFFERED)
    val events: Flow<MealsNavEvent> = _events.receiveAsFlow()

    private var analysisJob: Job? = null
    private var searchJob: Job? = null

    init {
        viewModelScope.launch {
            preferencesRepository.dailyCalorieTarget.collectLatest { target ->
                if (target != null) _state.update { it.copy(calorieTarget = target) }
            }
        }
        viewModelScope.launch {
            repository.observeTodayPendingMeals().collectLatest { pending ->
                val previousIds = pendingMeals.value.map { it.localId }
                pendingMeals.value = pending
                // The only info message is "saved offline, will sync"; it is out of date once nothing is waiting.
                if (pending.isEmpty()) _state.update { it.copy(infoMessage = null) }
                // A row that left the queue was either synced or rejected; reload so the day shows the server's view.
                if (!pending.map { it.localId }.containsAll(previousIds)) loader.refresh(userRequested = false)
            }
        }
        viewModelScope.launch {
            combine(loader.state, pendingMeals, localDayTicker()) { load, pending, today ->
                load to mealsDayOf(load.data.orEmpty(), pending, today, ZoneId.systemDefault())
            }
                // Grouping by local day parses every timestamp: keep it off the main thread.
                .flowOn(Dispatchers.Default)
                .collect { (load, day) ->
                    _state.update {
                        it.copy(
                            todayMeals = day.todayMeals,
                            visiblePendingMeals = day.visiblePendingMeals,
                            weeklyCalories = day.weeklyCalories,
                            todayTotalCalories = day.todayTotalCalories,
                            showSkeleton = load.showSkeleton && day.visiblePendingMeals.isEmpty(),
                            refreshing = load.refreshing,
                            loadError = load.error?.takeIf { load.data == null }?.toUiText(),
                        )
                    }
                }
        }
    }

    /** The tab became visible: refetch only when the cached day is missing, changed locally or older than a minute. */
    fun onVisible() = loader.refreshIfStale()

    /** The refresh button. */
    fun refresh() = loader.refresh()

    /** Deleted meals leave the cached day through the repository, so the list updates without a refetch. */
    fun deleteMeal(mealId: String) {
        viewModelScope.launch {
            val res = repository.deleteMeal(mealId)
            if (res is ApiResult.Failure) {
                _state.update { it.copy(errorMessage = res.error.toUiText()) }
            }
        }
    }

    fun analyzePhoto(context: Context, uri: Uri) {
        analyzePhotoInternal(context = context, uri = uri, managedShareFile = null)
    }

    /**
     * Analyzes a validated image copied into `cacheDir/shared/shared_<uuid>.img` from Android Share Target,
     * deleting the isolated temp file in `finally` as soon as downscaling finishes.
     */
    fun analyzeSharedImage(context: Context, imagePath: String) {
        val file = IncomingSharedImage.resolveExistingManagedShareFile(context.cacheDir, imagePath)
        if (file == null) {
            _state.update {
                it.copy(
                    capturedPhotoPreview = null,
                    analyzing = false,
                    analysisError = UiText.Res(R.string.meals_error_photo_unreadable),
                )
            }
            return
        }
        analyzePhotoInternal(context = context, uri = Uri.fromFile(file), managedShareFile = file)
    }

    private fun analyzePhotoInternal(context: Context, uri: Uri, managedShareFile: File?) {
        analysisJob?.cancel()
        val cacheDir = context.cacheDir
        analysisJob = viewModelScope.launch {
            _state.update {
                it.copy(
                    capturedPhotoPreview = null,
                    analyzing = true,
                    analysisError = null,
                    analysisDraft = null,
                )
            }
            val bytes = try {
                ImageDownscaler.downscaleToJpegBytes(context, uri)
            } finally {
                withContext(NonCancellable + Dispatchers.IO) {
                    MealPhotoCache.deleteTempUri(cacheDir, uri)
                    if (managedShareFile != null) {
                        IncomingSharedImage.deleteTempFile(cacheDir, managedShareFile)
                    }
                }
            }
            if (bytes == null) {
                _state.update { it.copy(analyzing = false, analysisError = UiText.Res(R.string.meals_error_photo_unreadable)) }
                return@launch
            }
            val preview = MealPhotoPreview(bytes)
            _state.update { it.copy(capturedPhotoPreview = preview) }
            // The upload creates a server meal. Let it finish even if the user cancels, so that meal can be deleted.
            val jobRes = withContext(NonCancellable) { repository.uploadMealPhoto(bytes) }
            val started = when (jobRes) {
                is ApiResult.Success -> jobRes.data
                is ApiResult.Failure -> {
                    if (isActive) {
                        _state.update {
                            it.copy(
                                capturedPhotoPreview = null,
                                analyzing = false,
                                analysisError = jobRes.error.toUiText(),
                            )
                        }
                    }
                    return@launch
                }
            }
            val polled = try {
                ensureActive()
                repository.pollAnalysis(started.jobId)
            } catch (e: CancellationException) {
                discardServerMeal(started.mealId)
                throw e
            }
            when (polled) {
                is MealPollOutcome.Analyzed -> {
                    val nr = polled.response.nutritionResult ?: polled.response.result
                    val draft = buildDraftFromResult(
                        mealId = polled.response.mealId ?: started.mealId,
                        photoPreview = preview,
                        nr = nr,
                    )
                    _state.update { it.copy(analyzing = false, analysisDraft = draft, draftError = null) }
                    _events.send(MealsNavEvent.ToAnalysisResult)
                }
                is MealPollOutcome.Failed -> {
                    discardServerMeal(started.mealId)
                    val error = polled.error?.toUiText() ?: UiText.Res(R.string.meals_error_analysis_failed)
                    _state.update { it.copy(capturedPhotoPreview = null, analyzing = false, analysisError = error) }
                }
                MealPollOutcome.Timeout -> {
                    discardServerMeal(started.mealId)
                    _state.update {
                        it.copy(
                            capturedPhotoPreview = null,
                            analyzing = false,
                            analysisError = UiText.Res(R.string.meals_error_analysis_timeout),
                        )
                    }
                }
            }
        }
    }

    /** Stops the running analysis; its coroutine deletes the server meal the upload created. */
    fun cancelAnalysis() {
        analysisJob?.cancel()
        _state.update { it.copy(capturedPhotoPreview = null, analyzing = false, analysisError = null) }
    }

    /** Deletes an abandoned photo meal, finishing even when the calling coroutine is being cancelled. */
    private suspend fun discardServerMeal(mealId: String?) {
        if (mealId == null) return
        withContext(NonCancellable) { repository.discardMeal(mealId) }
    }

    fun updateDraftName(name: String) {
        _state.update { s -> s.copy(analysisDraft = s.analysisDraft?.copy(dishName = name), draftError = null) }
    }

    fun updateDraftCalories(text: String) {
        val cleaned = normalizeDecimalInput(text)
        _state.update { s ->
            s.copy(
                analysisDraft = s.analysisDraft?.copy(caloriesText = cleaned, selectedPortionIndex = -1),
                draftError = null,
            )
        }
    }

    fun selectPortionOption(index: Int) {
        _state.update { s ->
            val draft = s.analysisDraft ?: return@update s
            s.copy(analysisDraft = MealDraftMath.selectPortion(draft, index), draftError = null)
        }
    }

    fun removeDraftItem(id: String) {
        _state.update { s ->
            val draft = s.analysisDraft ?: return@update s
            s.copy(analysisDraft = MealDraftMath.removeDraftItem(draft, id), draftError = null)
        }
    }

    fun addIngredientToDraft(ing: IngredientDto) {
        _state.update { s ->
            val draft = s.analysisDraft ?: return@update s
            val item = EditableMealItem(
                id = "${ing.id}-${System.nanoTime()}",
                name = ing.nameVi,
                grams = 100.0,
                calories = ing.caloriesPer100g,
                proteinG = ing.proteinPer100g,
                carbsG = ing.carbsPer100g,
                fatG = ing.fatPer100g,
                ingredientId = ing.id,
            )
            s.copy(
                analysisDraft = MealDraftMath.addDraftItem(draft, item),
                draftError = null,
                ingredientQuery = "",
                ingredientResults = emptyList(),
                ingredientResultsFor = null,
            )
        }
    }

    fun saveAnalysisDraft() {
        val draft = _state.value.analysisDraft ?: return
        val mealId = draft.mealId
        val name = draft.dishName.trim().ifBlank { "Bữa ăn đã chụp" }
        mealInputError(name, draft.caloriesText, draft.items)?.let { message ->
            _state.update { it.copy(draftError = UiText.Res(message)) }
            return
        }
        val calories = draft.caloriesText.toDouble()
        val updatedIngredients = draft.items.map { item ->
            buildJsonObject {
                put("name", JsonPrimitive(item.name))
                put("grams", JsonPrimitive(item.grams))
                put("kcal", JsonPrimitive(item.calories))
                put("protein_g", JsonPrimitive(item.proteinG))
                put("carbs_g", JsonPrimitive(item.carbsG))
                put("fat_g", JsonPrimitive(item.fatG))
            }
        }
        val nutrition = (draft.rawNutrition ?: NutritionResultDto()).copy(
            dishName = name,
            mealType = draft.mealType,
            calories = calories,
            proteinG = draft.proteinG,
            carbsG = draft.carbsG,
            fatG = draft.fatG,
            // Never resurrect rawNutrition.ingredients when the user deleted all items.
            ingredients = updatedIngredients,
        )

        viewModelScope.launch {
            _state.update { it.copy(saving = true, draftError = null, infoMessage = null) }
            var queuedOffline = false
            val error: UiText? = if (mealId != null) {
                when (val res = repository.updateAnalyzedMeal(mealId, MealUpdateBody(name = name, nutritionResult = nutrition))) {
                    is ApiResult.Success -> null
                    is ApiResult.Failure -> res.error.toUiText()
                }
            } else {
                val res = repository.createManualMeal(
                    MealCreateBody(
                        name = name,
                        mealType = draft.mealType,
                        ingredients = listOf(
                            MealCreateIngredientBody(
                                ingredientName = name,
                                grams = 100.0,
                                manualCalories = calories,
                                calories = calories,
                            ),
                        ),
                    ),
                )
                when (res) {
                    is ManualMealSaveResult.Synced -> null
                    ManualMealSaveResult.QueuedOffline -> {
                        queuedOffline = true
                        null
                    }
                    is ManualMealSaveResult.Failed -> res.error.toUiText()
                }
            }
            if (error != null) {
                // Keep the draft so the user's edits stay on screen and can be saved again.
                _state.update { it.copy(saving = false, draftError = error) }
                return@launch
            }
            _state.update {
                it.copy(
                    saving = false,
                    capturedPhotoPreview = null,
                    analysisDraft = null,
                    infoMessage = if (queuedOffline) UiText.Res(R.string.meals_info_saved_offline) else null,
                )
            }
            loader.refresh(userRequested = false)
            _events.send(MealsNavEvent.BackToList)
        }
    }

    fun discardAnalysisDraft() {
        val mealId = _state.value.analysisDraft?.mealId
        _state.update { it.copy(capturedPhotoPreview = null, analysisDraft = null, draftError = null) }
        if (mealId != null) {
            viewModelScope.launch { discardServerMeal(mealId) }
        }
    }

    // Manual entry actions
    fun onManualNameChange(v: String) = _state.update { it.copy(manualName = v, errorMessage = null) }
    fun onManualMealTypeChange(v: String) =
        _state.update { it.copy(manualMealType = v, manualMealTypeChosen = true) }

    /** The form opened: preselect the meal around now unless the user already picked one for this entry. */
    fun onManualEntryOpened() = _state.update {
        if (it.manualMealTypeChosen) it else it.copy(manualMealType = mealTypeAround(LocalTime.now()))
    }

    fun onManualCaloriesChange(v: String) {
        val cleaned = normalizeDecimalInput(v)
        _state.update { s ->
            val targetKcal = cleaned.toDoubleOrNull()
            val scaledItems = if (s.manualBaseItems.isNotEmpty() && targetKcal != null && targetKcal > 0.0) {
                MealDraftMath.scaleItemsToCalories(s.manualBaseItems, targetKcal)
            } else {
                s.manualItems
            }
            s.copy(manualCaloriesText = cleaned, manualItems = scaledItems, errorMessage = null)
        }
    }
    fun onManualNotesChange(v: String) = _state.update { it.copy(manualNotes = v, errorMessage = null) }

    fun onManualItemGramsChange(id: String, gramsText: String) {
        _state.update { s ->
            val next = MealDraftMath.updateManualItemGrams(s.manualItems, s.manualBaseItems, id, gramsText)
                ?: return@update s
            s.copy(
                manualItems = next,
                manualBaseItems = next,
                manualCaloriesText = next.sumOf { it.calories }.roundToInt().toString(),
                errorMessage = null,
            )
        }
    }

    fun onIngredientQueryChange(q: String) {
        _state.update { it.copy(ingredientQuery = q) }
        searchJob?.cancel()
        if (q.trim().length < 2) {
            _state.update { it.copy(ingredientResults = emptyList(), ingredientResultsFor = null) }
            return
        }
        searchJob = viewModelScope.launch {
            delay(300)
            val res = repository.searchIngredients(q)
            if (res is ApiResult.Success) {
                _state.update { it.copy(ingredientResults = res.data, ingredientResultsFor = q) }
            }
        }
    }

    fun addIngredientToManual(ing: IngredientDto) {
        val item = EditableMealItem(
            id = "${ing.id}-${System.nanoTime()}",
            name = ing.nameVi,
            grams = 100.0,
            calories = ing.caloriesPer100g,
            proteinG = ing.proteinPer100g,
            carbsG = ing.carbsPer100g,
            fatG = ing.fatPer100g,
            ingredientId = ing.id,
        )
        _state.update { s ->
            val next = s.manualItems + item
            s.copy(
                manualItems = next,
                manualBaseItems = next,
                manualName = s.manualName.ifBlank { ing.nameVi },
                errorMessage = null,
                manualCaloriesText = next.sumOf { it.calories }.roundToInt().toString(),
                ingredientQuery = "",
                ingredientResults = emptyList(),
                ingredientResultsFor = null,
            )
        }
    }

    fun removeManualItem(id: String) {
        _state.update { s ->
            val next = s.manualItems.filterNot { it.id == id }
            s.copy(
                manualItems = next,
                manualBaseItems = next,
                manualCaloriesText = if (next.isNotEmpty()) next.sumOf { it.calories }.roundToInt().toString() else s.manualCaloriesText,
                errorMessage = null,
            )
        }
    }

    fun saveManualMeal() {
        val s = _state.value
        val name = s.manualName.trim()
        mealInputError(name, s.manualCaloriesText, s.manualItems, s.manualNotes)?.let { message ->
            _state.update { it.copy(errorMessage = UiText.Res(message)) }
            return
        }
        val kcal = s.manualCaloriesText.toDouble()
        val ingredients = if (s.manualItems.isNotEmpty()) {
            s.manualItems.map { item ->
                MealCreateIngredientBody(
                    ingredientName = item.name,
                    ingredientId = item.ingredientId,
                    grams = item.grams,
                    manualCalories = item.calories,
                    calories = item.calories,
                    proteinG = item.proteinG,
                    carbsG = item.carbsG,
                    fatG = item.fatG,
                )
            }
        } else {
            listOf(
                MealCreateIngredientBody(
                    ingredientName = name,
                    grams = 100.0,
                    manualCalories = kcal,
                    calories = kcal,
                ),
            )
        }

        viewModelScope.launch {
            _state.update { it.copy(saving = true, errorMessage = null, infoMessage = null) }
            when (
                val res = repository.createManualMeal(
                    MealCreateBody(
                        name = name,
                        notes = s.manualNotes.trim().ifBlank { null },
                        mealType = s.manualMealType,
                        ingredients = ingredients,
                    ),
                )
            ) {
                is ManualMealSaveResult.Synced -> {
                    _state.update {
                        it.copy(
                            saving = false,
                            manualName = "",
                            manualCaloriesText = "",
                            manualNotes = "",
                            manualItems = emptyList(),
                            manualBaseItems = emptyList(),
                            manualMealTypeChosen = false,
                        )
                    }
                    loader.refresh(userRequested = false)
                    _events.send(MealsNavEvent.BackToList)
                }
                ManualMealSaveResult.QueuedOffline -> {
                    _state.update {
                        it.copy(
                            saving = false,
                            manualName = "",
                            manualCaloriesText = "",
                            manualNotes = "",
                            manualItems = emptyList(),
                            manualBaseItems = emptyList(),
                            manualMealTypeChosen = false,
                            infoMessage = UiText.Res(R.string.meals_info_saved_offline),
                        )
                    }
                    _events.send(MealsNavEvent.BackToList)
                }
                is ManualMealSaveResult.Failed -> {
                    _state.update { it.copy(saving = false, errorMessage = res.error.toUiText()) }
                }
            }
        }
    }
}

/** The meal type most likely meant at [time], split at the same hours the coach uses. */
internal fun mealTypeAround(time: LocalTime): String = CoachMomentSelector.slotAround(time).name.lowercase()

/** The editable draft for an analysis result; [now] fills in the meal type when the server did not name one. */
internal fun buildDraftFromResult(
    mealId: String?,
    photoPreview: MealPhotoPreview?,
    nr: NutritionResultDto?,
    now: LocalTime = LocalTime.now(),
): AnalysisDraftUi {
    val baseCalories = nr?.calories ?: 0.0
    val parsedPortions = nr?.portionOptions.orEmpty().mapIndexedNotNull { idx, obj ->
        val label = obj["label"]?.jsonPrimitive?.contentOrNull
            ?: obj["name"]?.jsonPrimitive?.contentOrNull
            ?: obj["size"]?.jsonPrimitive?.contentOrNull
            ?: return@mapIndexedNotNull null
        val mult = obj["multiplier"]?.jsonPrimitive?.doubleOrNull
            ?: obj["factor"]?.jsonPrimitive?.doubleOrNull
            ?: obj["scale"]?.jsonPrimitive?.doubleOrNull
            ?: 1.0
        val kcal = obj["calories"]?.jsonPrimitive?.doubleOrNull
            ?: obj["kcal"]?.jsonPrimitive?.doubleOrNull
            ?: (baseCalories * mult)
        PortionOptionUi(label = label, calories = kcal, multiplier = mult)
    }
    val parsedItems = nr?.ingredients.orEmpty().mapIndexedNotNull { idx, obj ->
        val name = obj["name"]?.jsonPrimitive?.contentOrNull
            ?: obj["ingredient_name"]?.jsonPrimitive?.contentOrNull
            ?: return@mapIndexedNotNull null
        val grams = obj["grams"]?.jsonPrimitive?.doubleOrNull ?: 100.0
        val kcal = obj["kcal"]?.jsonPrimitive?.doubleOrNull
            ?: obj["calories"]?.jsonPrimitive?.doubleOrNull
            ?: 0.0
        EditableMealItem(
            id = "ai-$idx",
            name = name,
            grams = grams,
            calories = kcal,
            proteinG = obj["protein_g"]?.jsonPrimitive?.doubleOrNull ?: 0.0,
            carbsG = obj["carbs_g"]?.jsonPrimitive?.doubleOrNull ?: 0.0,
            fatG = obj["fat_g"]?.jsonPrimitive?.doubleOrNull ?: 0.0,
        )
    }
    val baseProtein = nr?.proteinG ?: 0.0
    val baseCarbs = nr?.carbsG ?: 0.0
    val baseFat = nr?.fatG ?: 0.0
    return AnalysisDraftUi(
        mealId = mealId,
        photoPreview = photoPreview,
        dishName = nr?.dishName.orEmpty().ifBlank { "Món ăn nhận diện" },
        mealType = nr?.mealType ?: mealTypeAround(now),
        caloriesText = baseCalories.roundToInt().toString(),
        proteinG = baseProtein,
        carbsG = baseCarbs,
        fatG = baseFat,
        portionOptions = parsedPortions,
        items = parsedItems,
        warnings = nr?.warnings.orEmpty(),
        rawNutrition = nr,
        baseCalories = baseCalories,
        baseProteinG = baseProtein,
        baseCarbsG = baseCarbs,
        baseFatG = baseFat,
        baseItems = parsedItems,
    )
}
