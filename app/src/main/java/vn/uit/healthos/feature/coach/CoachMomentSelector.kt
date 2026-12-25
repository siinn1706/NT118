package vn.uit.healthos.feature.coach

import vn.uit.healthos.feature.climate.ClimateCoach
import vn.uit.healthos.feature.climate.OutdoorWarning
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit

/**
 * Picks the coach's moment for one instant. Pure: no Android, no clock, no I/O. The rules decide when to speak and
 * what about; the text is written later (locally, or by the model).
 */
object CoachMomentSelector {

    const val BEDTIME_LEAD_MIN = 45L
    const val HYDRATION_GAP_MIN = 120L

    /** In the heat the reminder comes sooner than [HYDRATION_GAP_MIN], but not right after a drink. */
    const val HEAT_HYDRATION_GAP_MIN = 45L
    const val PRE_EVENT_MIN_START = 30
    const val PRE_EVENT_MAX_START = 90
    const val MORNING_BRIEF_MIN = 60L
    private const val BREAKFAST_WINDOW_MIN = 150L
    private const val MOVE_FRACTION = 0.5
    private const val MAX_HOLD_MIN = 60L

    private val LUNCH_START = LocalTime.of(11, 0)
    private val LUNCH_END = LocalTime.of(13, 0)
    private val DINNER_START = LocalTime.of(17, 30)
    private val DINNER_END = LocalTime.of(19, 30)
    private val MOVE_START = LocalTime.of(15, 0)
    private val MOVE_END = LocalTime.of(19, 0)
    private val RECAP_START = LocalTime.of(20, 0)

    /** Where "the meal around now" switches from breakfast to lunch to dinner, for the pre-event reminder. */
    private val LUNCH_SLOT_FROM = LocalTime.of(10, 30)
    private val DINNER_SLOT_FROM = LocalTime.of(15, 30)

    fun select(ctx: CoachContext): CoachMomentPick {
        val now = ctx.now
        val day = awakeSpan(now, ctx.sleepWindow)
        val moment = pick(ctx, day)
        val validUntil = nextBoundary(ctx, day)
        return CoachMomentPick(
            moment = moment,
            validUntilMs = validUntil.toInstant().toEpochMilli(),
            facts = factsFor(moment, ctx, day),
        )
    }

    /** One waking span: wake-up to the bedtime that ends it. [wakeAt] may be on the day before [now]. */
    internal data class Span(val wakeAt: ZonedDateTime, val bedtimeAt: ZonedDateTime) {
        fun awake(now: ZonedDateTime) = !now.isBefore(wakeAt) && now.isBefore(bedtimeAt)
    }

    internal fun awakeSpan(now: ZonedDateTime, window: SleepWindow): Span {
        val day = coachDay(now, window)
        val wakeAt = day.atTime(window.wakeTime).atZone(now.zone)
        val bedDate = if (window.bedtime.isAfter(window.wakeTime)) day else day.plusDays(1)
        val bedtimeAt = bedDate.atTime(window.bedtime).atZone(now.zone)
        return Span(wakeAt, bedtimeAt)
    }

    private fun pick(ctx: CoachContext, span: Span): CoachMoment {
        val now = ctx.now
        if (!span.awake(now)) return CoachMoment.STEADY

        val windDownFrom = span.bedtimeAt.minusMinutes(BEDTIME_LEAD_MIN)
        if (!now.isBefore(windDownFrom)) return CoachMoment.BEDTIME_WINDDOWN

        val event = ctx.nextEvent
        if (event != null &&
            event.startsInMin in PRE_EVENT_MIN_START..PRE_EVENT_MAX_START &&
            event.kind != EventKind.OTHER &&
            ctx.mealsKnown &&
            slotAround(now.toLocalTime()) !in ctx.mealsLoggedToday
        ) {
            return CoachMoment.PRE_EVENT_FUEL
        }

        val behindOnWater = ctx.waterTargetMl > 0 && ctx.waterMl < expectedWaterMl(ctx, span)
        val heat = ctx.apparentTempC
        if (heat != null && heat >= ClimateCoach.HEAT_THRESHOLD_C && behindOnWater &&
            minutesSinceWater(ctx, span) >= HEAT_HYDRATION_GAP_MIN
        ) {
            return CoachMoment.HEAT_HYDRATION
        }
        if (behindOnWater && !ctx.serverWaterAhead && minutesSinceWater(ctx, span) >= HYDRATION_GAP_MIN) {
            return CoachMoment.HYDRATION_GAP
        }

        if (ctx.mealsKnown) {
            val time = now.toLocalTime()
            val breakfastEnd = span.wakeAt.plusMinutes(BREAKFAST_WINDOW_MIN)
            when {
                !now.isBefore(span.wakeAt) && now.isBefore(breakfastEnd) &&
                    MealSlot.BREAKFAST !in ctx.mealsLoggedToday -> return CoachMoment.MEAL_BREAKFAST
                time.inRange(LUNCH_START, LUNCH_END) && MealSlot.LUNCH !in ctx.mealsLoggedToday ->
                    return CoachMoment.MEAL_LUNCH
                time.inRange(DINNER_START, DINNER_END) && MealSlot.DINNER !in ctx.mealsLoggedToday ->
                    return CoachMoment.MEAL_DINNER
            }
        }

        if (now.toLocalTime().inRange(MOVE_START, MOVE_END) &&
            ctx.stepGoal > 0 && ctx.stepsToday < ctx.stepGoal * MOVE_FRACTION
        ) {
            return CoachMoment.MOVE_NUDGE
        }
        if (now.isBefore(span.wakeAt.plusMinutes(MORNING_BRIEF_MIN))) return CoachMoment.MORNING_BRIEF
        if (!now.toLocalTime().isBefore(RECAP_START) || now.toLocalDate() != span.wakeAt.toLocalDate()) {
            // 20:00 onward, or after midnight while still inside the same waking span.
            return CoachMoment.DAY_RECAP
        }
        return CoachMoment.STEADY
    }

    /** Water that should be drunk by now if the target is spread evenly over the waking span. */
    private fun expectedWaterMl(ctx: CoachContext, span: Span): Double {
        val total = ChronoUnit.MINUTES.between(span.wakeAt, span.bedtimeAt).coerceAtLeast(1)
        val elapsed = ChronoUnit.MINUTES.between(span.wakeAt, ctx.now).coerceIn(0, total)
        return ctx.waterTargetMl.toDouble() * elapsed / total
    }

    /** Minutes since the last drink, never counting time before waking up, and never negative. */
    internal fun minutesSinceWater(ctx: CoachContext, span: Span): Long {
        val wakeMs = span.wakeAt.toInstant().toEpochMilli()
        val since = maxOf(ctx.lastWaterAtMs ?: wakeMs, wakeMs)
        return ((ctx.now.toInstant().toEpochMilli() - since) / 60_000L).coerceAtLeast(0)
    }

    internal fun slotAround(time: LocalTime): MealSlot = when {
        time.isBefore(LUNCH_SLOT_FROM) -> MealSlot.BREAKFAST
        time.isBefore(DINNER_SLOT_FROM) -> MealSlot.LUNCH
        else -> MealSlot.DINNER
    }

    private fun LocalTime.inRange(start: LocalTime, end: LocalTime) = !isBefore(start) && isBefore(end)

    /**
     * The next instant at which the pick can change on its own as time passes (a window opening or closing, the
     * water gaps, an event getting close). Data changes are handled separately by recomputing. Capped at an
     * hour so a missed alarm cannot leave a stale pick for long.
     */
    internal fun nextBoundary(ctx: CoachContext, span: Span): ZonedDateTime {
        val now = ctx.now
        val candidates = mutableListOf<ZonedDateTime>()
        candidates += span.wakeAt
        candidates += span.wakeAt.plusMinutes(MORNING_BRIEF_MIN)
        candidates += span.wakeAt.plusMinutes(BREAKFAST_WINDOW_MIN)
        candidates += span.wakeAt.plusMinutes(HYDRATION_GAP_MIN)
        candidates += span.wakeAt.plusMinutes(HEAT_HYDRATION_GAP_MIN)
        candidates += span.bedtimeAt.minusMinutes(BEDTIME_LEAD_MIN)
        candidates += span.bedtimeAt
        // The next waking span starts at the next wake time.
        candidates += span.wakeAt.plusDays(1)
        for (date in listOf(now.toLocalDate().minusDays(1), now.toLocalDate(), now.toLocalDate().plusDays(1))) {
            candidates += atTime(date, LUNCH_START, now)
            candidates += atTime(date, LUNCH_END, now)
            candidates += atTime(date, DINNER_START, now)
            candidates += atTime(date, DINNER_END, now)
            candidates += atTime(date, MOVE_START, now)
            candidates += atTime(date, MOVE_END, now)
            candidates += atTime(date, RECAP_START, now)
            candidates += atTime(date, LUNCH_SLOT_FROM, now)
            candidates += atTime(date, DINNER_SLOT_FROM, now)
        }
        ctx.lastWaterAtMs?.let {
            val lastWater = ZonedDateTime.ofInstant(Instant.ofEpochMilli(it), now.zone)
            candidates += lastWater.plusMinutes(HYDRATION_GAP_MIN)
            candidates += lastWater.plusMinutes(HEAT_HYDRATION_GAP_MIN)
        }
        if (ctx.waterTargetMl > 0 && ctx.waterMl in 0 until ctx.waterTargetMl) {
            // The even-pace water line rises with time, so "behind on water" can start later without any new data.
            val total = ChronoUnit.MINUTES.between(span.wakeAt, span.bedtimeAt).coerceAtLeast(1)
            val catchUpMin = (total.toDouble() * ctx.waterMl / ctx.waterTargetMl).toLong() + 1
            candidates += span.wakeAt.plusMinutes(catchUpMin)
        }
        ctx.nextEvent?.let { event ->
            val start = event.beginMs
                ?.let { ZonedDateTime.ofInstant(Instant.ofEpochMilli(it), now.zone) }
                ?: now.plusMinutes(event.startsInMin.toLong())
            candidates += start.minusMinutes(PRE_EVENT_MAX_START.toLong())
            candidates += start.minusMinutes(PRE_EVENT_MIN_START.toLong())
            candidates += start
        }
        val cap = now.plusMinutes(MAX_HOLD_MIN)
        return (candidates.filter { it.isAfter(now) } + cap).minBy { it.toInstant() }
    }

    private fun atTime(date: LocalDate, time: LocalTime, now: ZonedDateTime): ZonedDateTime =
        date.atTime(time).atZone(now.zone)

    private fun factsFor(moment: CoachMoment, ctx: CoachContext, span: Span): CoachFacts {
        val kcalLeft = if (ctx.kcalIn != null && ctx.kcalTarget != null) {
            (ctx.kcalTarget - ctx.kcalIn).toInt()
        } else {
            null
        }
        val waterFacts = CoachFacts(
            waterMl = ctx.waterMl,
            waterTargetMl = ctx.waterTargetMl,
            minutesSinceWater = if (ctx.serverWaterAhead) null else minutesSinceWater(ctx, span).toInt().coerceIn(0, 1440),
        )
        return when (moment) {
            CoachMoment.HYDRATION_GAP -> waterFacts
            CoachMoment.HEAT_HYDRATION -> waterFacts.copy(apparentTempC = ctx.apparentTempC)
            CoachMoment.MEAL_BREAKFAST, CoachMoment.MEAL_LUNCH, CoachMoment.MEAL_DINNER ->
                CoachFacts(kcalLeft = kcalLeft, mealsLogged = ctx.mealsLoggedToday.sorted())
            CoachMoment.PRE_EVENT_FUEL -> CoachFacts(
                eventKind = ctx.nextEvent?.kind,
                eventStartsInMin = ctx.nextEvent?.startsInMin?.coerceIn(0, 180),
                eventDurationMin = ctx.nextEvent?.durationMin?.coerceIn(0, 720),
                mealsLogged = ctx.mealsLoggedToday.sorted(),
            )
            CoachMoment.MOVE_NUDGE -> CoachFacts(
                steps = ctx.stepsToday,
                stepGoal = ctx.stepGoal,
                outdoorWarning = ctx.outdoorWarning,
                indoorOnly = ctx.outdoorWarning != OutdoorWarning.NONE,
            )
            CoachMoment.DAY_RECAP -> CoachFacts(
                steps = ctx.stepsToday,
                stepGoal = ctx.stepGoal,
                waterMl = ctx.waterMl,
                waterTargetMl = ctx.waterTargetMl,
                kcalLeft = kcalLeft,
            )
            CoachMoment.BEDTIME_WINDDOWN, CoachMoment.MORNING_BRIEF, CoachMoment.STEADY -> CoachFacts()
        }
    }
}
