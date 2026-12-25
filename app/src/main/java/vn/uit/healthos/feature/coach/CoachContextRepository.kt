package vn.uit.healthos.feature.coach

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import vn.uit.healthos.core.data.db.Snapshot
import vn.uit.healthos.core.data.session.AppPreferencesRepository
import vn.uit.healthos.feature.climate.OutdoorWarning
import vn.uit.healthos.feature.hydration.HydrationRepository
import vn.uit.healthos.feature.meals.MealLocalDays
import vn.uit.healthos.feature.meals.MealResponseDto
import vn.uit.healthos.feature.meals.MealsRepository
import vn.uit.healthos.feature.meals.PendingMealEntity
import vn.uit.healthos.feature.widget.TodayRaw
import vn.uit.healthos.feature.widget.TodaySnapshotRepository
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import javax.inject.Inject
import javax.inject.Singleton

/** Which meal a logged entry counts as, and what the meal cache says about today. */
internal object MealSlots {
    /**
     * `breakfast`, `lunch` and `dinner` are taken as stated. A missing type or a snack is placed by the hour it was
     * logged, using the same boundaries the selector uses for "the meal around now".
     */
    fun slotOf(mealType: String?, loggedAtLocal: LocalTime): MealSlot =
        when (mealType?.trim()?.lowercase()) {
            "breakfast" -> MealSlot.BREAKFAST
            "lunch" -> MealSlot.LUNCH
            "dinner" -> MealSlot.DINNER
            else -> CoachMomentSelector.slotAround(loggedAtLocal)
        }

    /** Slots already eaten today, from the cached server meals plus meals still queued on this phone. */
    fun loggedToday(
        meals: List<MealResponseDto>,
        pending: List<PendingMealEntity>,
        today: LocalDate,
        zone: ZoneId,
    ): Set<MealSlot> {
        val fromServer = meals.mapNotNull { meal ->
            val at = MealLocalDays.parseInstant(meal.loggedAt)?.atZone(zone) ?: return@mapNotNull null
            if (at.toLocalDate() != today) return@mapNotNull null
            slotOf(meal.nutritionResult?.mealType, at.toLocalTime())
        }
        val fromQueue = pending.mapNotNull { meal ->
            val at = MealLocalDays.parseInstant(meal.loggedAtIso)?.atZone(zone) ?: return@mapNotNull null
            if (at.toLocalDate() != today) return@mapNotNull null
            slotOf(meal.mealType, at.toLocalTime())
        }
        return (fromServer + fromQueue).toSet()
    }

    /** The cache can only say "nothing eaten yet" when the server confirmed it today; an older snapshot cannot. */
    fun isKnown(snapshot: Snapshot<List<MealResponseDto>>?, today: LocalDate, zone: ZoneId): Boolean {
        val confirmedOn = snapshot?.let {
            Instant.ofEpochMilli(it.updatedAtMs).atZone(zone).toLocalDate()
        }
        return confirmedOn == today
    }
}

/**
 * Gathers every signal the coach needs from local sources only (Room, DataStore, the calendar and the stored sleep
 * window). A source that fails leaves its field empty instead of failing the whole read.
 */
@Singleton
class CoachContextRepository @Inject constructor(
    private val todaySnapshotRepository: TodaySnapshotRepository,
    private val hydrationRepository: HydrationRepository,
    private val mealsRepository: MealsRepository,
    private val calendarSignalSource: CalendarSignalSource,
    private val sleepScheduleResolver: SleepScheduleResolver,
    private val preferencesRepository: AppPreferencesRepository,
) {
    suspend fun current(now: ZonedDateTime = ZonedDateTime.now()): CoachContext {
        val zone = now.zone
        val today = now.toLocalDate()
        val nowMs = now.toInstant().toEpochMilli()

        val raw: TodayRaw? = guarded("today") { todaySnapshotRepository.observeTodayRaw().first() }
        val lastWaterAt = guarded("lastWater") { hydrationRepository.lastLoggedAtMs() }
        val snapshot = guarded("meals") { mealsRepository.cachedWeek.first() }
        val pending = guarded("pendingMeals") { mealsRepository.observeTodayPendingMeals().first() }.orEmpty()
        val climate = guarded("climate") { todaySnapshotRepository.storedClimate(nowMs) }
        val prefs = guarded("prefs") { preferencesRepository.current() }
        val event = if (prefs?.calendarSignalsEnabled != false) {
            guarded("calendar") { calendarSignalSource.nextEvent(nowMs) }
        } else {
            null
        }
        val sleepWindow = guarded("sleep") { sleepScheduleResolver.current(zone) } ?: SleepWindow.Default
        val metrics = raw?.metrics

        return CoachContext(
            now = now,
            stepsToday = metrics?.stepsToday ?: 0,
            stepGoal = metrics?.stepGoal ?: prefs?.stepGoal ?: 0,
            kcalIn = metrics?.caloriesIn,
            kcalTarget = metrics?.calorieTarget,
            waterMl = metrics?.hydrationMl ?: 0,
            waterTargetMl = metrics?.hydrationTargetMl ?: 0,
            lastWaterAtMs = lastWaterAt,
            serverWaterAhead = raw?.serverWaterAhead ?: false,
            mealsLoggedToday = MealSlots.loggedToday(snapshot?.value.orEmpty(), pending, today, zone),
            mealsKnown = MealSlots.isKnown(snapshot, today, zone),
            apparentTempC = climate?.apparentTempC,
            outdoorWarning = climate?.outdoorWarning ?: OutdoorWarning.NONE,
            nextEvent = event,
            sleepWindow = sleepWindow,
        )
    }

    /** Runs [block]; a failure is logged without its message (which could carry user text) and yields null. */
    private suspend fun <T> guarded(source: String, block: suspend () -> T): T? =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Coach signal '$source' unavailable: ${e.javaClass.simpleName}")
            null
        }

    private companion object {
        const val TAG = "CoachContext"
    }
}
