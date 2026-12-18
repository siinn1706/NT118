package vn.uit.healthos.feature.coach

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import vn.uit.healthos.feature.climate.OutdoorWarning
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime

/** Moments the coach can speak about, in priority order: when two apply at once, the earlier one wins. */
enum class CoachMoment {
    BEDTIME_WINDDOWN,
    PRE_EVENT_FUEL,
    HEAT_HYDRATION,
    HYDRATION_GAP,
    MEAL_BREAKFAST,
    MEAL_LUNCH,
    MEAL_DINNER,
    MOVE_NUDGE,
    MORNING_BRIEF,
    DAY_RECAP,
    STEADY,
}

/** What a calendar event is about. Only this category ever leaves the calendar reader, never the title. */
enum class EventKind { CLASS, EXAM, WORKOUT, MEETING, OTHER }

enum class MealSlot { BREAKFAST, LUNCH, DINNER }

/** Where the bedtime and wake time came from, shown in Settings. */
enum class SleepSource { PHONE, ACCOUNT, DEFAULT }

/**
 * Bedtime and wake time. [bedtime] may fall after midnight (00:30) and so be earlier on the clock than [wakeTime].
 */
data class SleepWindow(
    val bedtime: LocalTime,
    val wakeTime: LocalTime,
    val source: SleepSource,
) {
    companion object {
        val DEFAULT_BEDTIME: LocalTime = LocalTime.of(23, 0)
        val DEFAULT_WAKE_TIME: LocalTime = LocalTime.of(6, 30)
        val Default = SleepWindow(DEFAULT_BEDTIME, DEFAULT_WAKE_TIME, SleepSource.DEFAULT)
    }
}

/** The next relevant calendar event. Deliberately has no text field, so a title cannot be carried by accident. */
data class CalendarEventSignal(
    val kind: EventKind,
    val startsInMin: Int,
    val durationMin: Int,
    val beginMs: Long? = null,
)

/** Everything the selector needs, read locally with no network call. */
data class CoachContext(
    val now: ZonedDateTime,
    val stepsToday: Int,
    val stepGoal: Int,
    val kcalIn: Double?,
    val kcalTarget: Int?,
    val waterMl: Int,
    val waterTargetMl: Int,
    /** Latest water log of any day, so a waking day that crosses midnight still measures correctly. */
    val lastWaterAtMs: Long?,
    /** The server's water total is above this phone's: someone logged elsewhere, so the drink time is unknown. */
    val serverWaterAhead: Boolean,
    val mealsLoggedToday: Set<MealSlot>,
    /** False while the meal cache is empty or older than today, so "not eaten yet" cannot be trusted. */
    val mealsKnown: Boolean,
    val apparentTempC: Double?,
    val outdoorWarning: OutdoorWarning,
    val nextEvent: CalendarEventSignal?,
    val sleepWindow: SleepWindow,
    val nextDoseAtMs: Long? = null,
)

/**
 * The facts a nudge may carry to the server. Mirrors the backend `CoachFacts` model field for field; every field is
 * a number, a flag or an enum, so free text cannot reach the model.
 */
@Serializable
data class CoachFacts(
    @SerialName("kcal_left") val kcalLeft: Int? = null,
    @SerialName("water_ml") val waterMl: Int? = null,
    @SerialName("water_target_ml") val waterTargetMl: Int? = null,
    @SerialName("minutes_since_water") val minutesSinceWater: Int? = null,
    val steps: Int? = null,
    @SerialName("step_goal") val stepGoal: Int? = null,
    @SerialName("apparent_temp_c") val apparentTempC: Double? = null,
    @SerialName("outdoor_warning") val outdoorWarning: OutdoorWarning = OutdoorWarning.NONE,
    @SerialName("event_kind") val eventKind: EventKind? = null,
    @SerialName("event_starts_in_min") val eventStartsInMin: Int? = null,
    @SerialName("event_duration_min") val eventDurationMin: Int? = null,
    @SerialName("meals_logged") val mealsLogged: List<MealSlot> = emptyList(),
    @SerialName("indoor_only") val indoorOnly: Boolean = false,
)

/** The moment chosen at one instant, how long the choice holds, and the facts to write about. */
data class CoachMomentPick(
    val moment: CoachMoment,
    val validUntilMs: Long,
    val facts: CoachFacts,
)

/**
 * The coach's own day, from one wake time to the next: a bedtime at 00:30 still belongs to the day before.
 * Used to key the notification log and to bound the selector's windows.
 */
fun coachDay(now: ZonedDateTime, sleepWindow: SleepWindow): LocalDate =
    if (now.toLocalTime().isBefore(sleepWindow.wakeTime)) now.toLocalDate().minusDays(1) else now.toLocalDate()
