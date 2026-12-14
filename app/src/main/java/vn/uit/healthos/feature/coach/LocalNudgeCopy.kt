package vn.uit.healthos.feature.coach

import android.content.Context
import androidx.annotation.StringRes
import dagger.hilt.android.qualifiers.ApplicationContext
import vn.uit.healthos.R
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt

/** Which strings and arguments a moment uses. Pure, so tests can check every moment without an Android device. */
internal data class CopySpec(
    @param:StringRes val titleRes: Int,
    @param:StringRes val bodyRes: Int,
    val bodyArgs: List<Any>,
    val action: CoachAction,
)

/**
 * The offline sentence for each moment, always Vietnamese. It is shown at once and replaced by the server's wording
 * when that arrives. The `when` has no `else`, so a new [CoachMoment] cannot compile without its copy.
 */
@Singleton
class LocalNudgeCopy @Inject constructor(
    @param:ApplicationContext private val context: Context,
) {
    fun title(moment: CoachMoment, facts: CoachFacts): String = context.getString(spec(moment, facts).titleRes)

    fun body(moment: CoachMoment, facts: CoachFacts): String {
        val spec = spec(moment, facts)
        return context.getString(spec.bodyRes, *spec.bodyArgs.toTypedArray())
    }

    fun action(moment: CoachMoment): CoachAction = spec(moment, CoachFacts()).action

    internal companion object {
        fun spec(moment: CoachMoment, facts: CoachFacts): CopySpec = when (moment) {
            CoachMoment.BEDTIME_WINDDOWN -> CopySpec(
                R.string.coach_bedtime_winddown_title,
                R.string.coach_bedtime_winddown_body,
                emptyList(),
                CoachAction.SLEEP_HYGIENE,
            )
            CoachMoment.PRE_EVENT_FUEL -> CopySpec(
                R.string.coach_pre_event_fuel_title,
                R.string.coach_pre_event_fuel_body,
                emptyList(),
                CoachAction.LOG_MEAL,
            )
            CoachMoment.HEAT_HYDRATION -> CopySpec(
                R.string.coach_heat_hydration_title,
                R.string.coach_heat_hydration_body,
                listOf((facts.apparentTempC ?: DEFAULT_HEAT_C).roundToInt()),
                CoachAction.LOG_WATER,
            )
            CoachMoment.HYDRATION_GAP -> CopySpec(
                R.string.coach_hydration_gap_title,
                R.string.coach_hydration_gap_body,
                listOf(((facts.minutesSinceWater ?: DEFAULT_GAP_MIN) / 60).coerceAtLeast(1)),
                CoachAction.LOG_WATER,
            )
            CoachMoment.MEAL_BREAKFAST -> CopySpec(
                R.string.coach_meal_breakfast_title,
                R.string.coach_meal_breakfast_body,
                emptyList(),
                CoachAction.LOG_MEAL,
            )
            CoachMoment.MEAL_LUNCH -> CopySpec(
                R.string.coach_meal_lunch_title,
                R.string.coach_meal_lunch_body,
                emptyList(),
                CoachAction.LOG_MEAL,
            )
            CoachMoment.MEAL_DINNER -> CopySpec(
                R.string.coach_meal_dinner_title,
                R.string.coach_meal_dinner_body,
                emptyList(),
                CoachAction.LOG_MEAL,
            )
            CoachMoment.MOVE_NUDGE -> CopySpec(
                R.string.coach_move_nudge_title,
                R.string.coach_move_nudge_body,
                emptyList(),
                CoachAction.WALK,
            )
            CoachMoment.MORNING_BRIEF -> CopySpec(
                R.string.coach_morning_brief_title,
                R.string.coach_morning_brief_body,
                emptyList(),
                CoachAction.LOG_WATER,
            )
            CoachMoment.DAY_RECAP -> CopySpec(
                R.string.coach_day_recap_title,
                R.string.coach_day_recap_body,
                emptyList(),
                CoachAction.NONE,
            )
            CoachMoment.STEADY -> CopySpec(
                R.string.coach_steady_title,
                R.string.coach_steady_body,
                emptyList(),
                CoachAction.NONE,
            )
        }

        private const val DEFAULT_HEAT_C = 32.0
        private const val DEFAULT_GAP_MIN = 120
    }
}
