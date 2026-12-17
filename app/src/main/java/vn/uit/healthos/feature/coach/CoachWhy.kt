package vn.uit.healthos.feature.coach

/** One fact the user can see as the reason for a nudge ("33 °C", "2,5 giờ chưa uống"). */
sealed interface WhyPart {
    data class Temperature(val celsius: Int) : WhyPart

    /** Time since the last drink, in minutes. */
    data class WaterGap(val minutes: Int) : WhyPart

    data class Event(val kind: EventKind, val startMs: Long) : WhyPart

    data class KcalLeft(val kcal: Int) : WhyPart

    data class Steps(val steps: Int, val goal: Int) : WhyPart
}

/** Turns the facts a nudge was written from into the chips under it. Pure, so it can be tested. */
object CoachWhy {
    const val MAX_PARTS = 2

    fun of(nudge: CoachNudge): List<WhyPart> {
        val facts = nudge.facts
        return buildList {
            when (nudge.moment) {
                CoachMoment.HEAT_HYDRATION -> {
                    facts.apparentTempC?.let { add(WhyPart.Temperature(Math.round(it).toInt())) }
                    facts.minutesSinceWater?.let { add(WhyPart.WaterGap(it)) }
                }
                CoachMoment.HYDRATION_GAP -> facts.minutesSinceWater?.let { add(WhyPart.WaterGap(it)) }
                CoachMoment.PRE_EVENT_FUEL -> {
                    val kind = facts.eventKind
                    val inMin = facts.eventStartsInMin
                    if (kind != null && inMin != null) add(WhyPart.Event(kind, nudge.computedAtMs + inMin * 60_000L))
                }
                CoachMoment.MEAL_DINNER -> facts.kcalLeft?.takeIf { it > 0 }?.let { add(WhyPart.KcalLeft(it)) }
                CoachMoment.MOVE_NUDGE -> {
                    val steps = facts.steps
                    val goal = facts.stepGoal
                    if (steps != null && goal != null && goal > 0) add(WhyPart.Steps(steps, goal))
                }
                else -> Unit
            }
        }.take(MAX_PARTS)
    }
}
