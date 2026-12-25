package vn.uit.healthos.feature.widget

import androidx.compose.runtime.Composable
import androidx.glance.LocalContext
import vn.uit.healthos.R
import vn.uit.healthos.feature.coach.CoachMoment
import vn.uit.healthos.feature.coach.CoachNudge
import vn.uit.healthos.feature.home.TodayMetrics
import kotlin.math.ceil

/**
 * The one-line coach hint under the numbers of the older widgets. Pure, so the choice of line can be tested. A hint
 * about a moment is only used while that moment is current; otherwise the widget shows what is left to reach its goal.
 */
internal object WidgetHint {

    sealed interface Hint {
        /** The coach's own title. */
        data class Coach(val text: String) : Hint

        data class WaterLeft(val ml: Int, val cups: Int) : Hint

        data class StepsLeft(val steps: Int, val minutes: Int) : Hint
    }

    private const val CUP_ML = HydrationWidget.CUP_ML
    private const val STEPS_PER_MINUTE = 120

    fun forKind(kind: WidgetKind, nudge: CoachNudge?, metrics: TodayMetrics, nowMs: Long): Hint? {
        val current = nudge?.takeIf { SmartCoachModel.isFresh(it, nowMs) }
        return when (kind) {
            WidgetKind.HYDRATION -> when {
                current != null && current.moment in WATER_MOMENTS -> Hint.Coach(current.title)
                else -> waterLeft(metrics)
            }
            WidgetKind.STEPS -> when {
                current?.moment == CoachMoment.MOVE_NUDGE -> Hint.Coach(current.title)
                else -> stepsLeft(metrics)
            }
            WidgetKind.VITAL_SCORE -> current?.let { Hint.Coach(it.title) }
            else -> null
        }
    }

    private val WATER_MOMENTS = setOf(CoachMoment.HYDRATION_GAP, CoachMoment.HEAT_HYDRATION)

    private fun waterLeft(metrics: TodayMetrics): Hint? {
        val left = metrics.hydrationTargetMl - metrics.hydrationMl
        if (metrics.hydrationTargetMl <= 0 || left <= 0) return null
        return Hint.WaterLeft(left, ceil(left / CUP_ML.toDouble()).toInt())
    }

    private fun stepsLeft(metrics: TodayMetrics): Hint? {
        val left = metrics.stepGoal - metrics.stepsToday
        if (metrics.stepGoal <= 0 || left <= 0) return null
        return Hint.StepsLeft(left, ceil(left / STEPS_PER_MINUTE.toDouble()).toInt())
    }
}

/** Draws [hint] as muted text; draws nothing when there is none. */
@Composable
internal fun HintLine(hint: WidgetHint.Hint?, maxLines: Int = 1) {
    if (hint == null) return
    val context = LocalContext.current
    val text = when (hint) {
        is WidgetHint.Hint.Coach -> hint.text
        is WidgetHint.Hint.WaterLeft -> context.getString(R.string.widget_hint_water_left, formatCount(hint.ml), hint.cups)
        is WidgetHint.Hint.StepsLeft -> context.getString(R.string.widget_hint_steps_left, formatCount(hint.steps), hint.minutes)
    }
    CaptionText(text, maxLines = maxLines)
}
