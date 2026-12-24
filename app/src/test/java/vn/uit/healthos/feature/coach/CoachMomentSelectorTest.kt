package vn.uit.healthos.feature.coach

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.uit.healthos.feature.climate.OutdoorWarning
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

class CoachMomentSelectorTest {

    private val zone = ZoneId.of("Asia/Ho_Chi_Minh")
    private val day = LocalDate.of(2026, 12, 14)

    private fun at(hour: Int, minute: Int = 0, date: LocalDate = day): ZonedDateTime =
        date.atTime(hour, minute).atZone(zone)

    /** A quiet day: every signal neutral so each test turns on exactly the thing it checks. */
    private fun ctx(
        now: ZonedDateTime,
        steps: Int = 8_000,
        water: Int = 2_000,
        waterTarget: Int = 2_000,
        lastWaterAt: ZonedDateTime? = null,
        serverAhead: Boolean = false,
        meals: Set<MealSlot> = setOf(MealSlot.BREAKFAST, MealSlot.LUNCH, MealSlot.DINNER),
        mealsKnown: Boolean = true,
        temp: Double? = null,
        warning: OutdoorWarning = OutdoorWarning.NONE,
        event: CalendarEventSignal? = null,
        window: SleepWindow = SleepWindow.Default,
        kcalIn: Double? = 1_200.0,
        kcalTarget: Int? = 2_000,
    ) = CoachContext(
        now = now,
        stepsToday = steps,
        stepGoal = 8_000,
        kcalIn = kcalIn,
        kcalTarget = kcalTarget,
        waterMl = water,
        waterTargetMl = waterTarget,
        lastWaterAtMs = lastWaterAt?.toInstant()?.toEpochMilli(),
        serverWaterAhead = serverAhead,
        mealsLoggedToday = meals,
        mealsKnown = mealsKnown,
        apparentTempC = temp,
        outdoorWarning = warning,
        nextEvent = event,
        sleepWindow = window,
    )

    private fun moment(c: CoachContext) = CoachMomentSelector.select(c).moment

    // ── one hit and one miss per moment ──────────────────────────────────────

    @Test fun bedtimeWinddown_hit() = assertEquals(CoachMoment.BEDTIME_WINDDOWN, moment(ctx(at(22, 30))))

    @Test fun bedtimeWinddown_miss_whenMoreThan45MinutesAway() =
        assertEquals(CoachMoment.DAY_RECAP, moment(ctx(at(22, 10))))

    @Test fun preEventFuel_hit() {
        val c = ctx(at(8, 0), meals = emptySet(), event = CalendarEventSignal(EventKind.EXAM, 60, 90), water = 0)
        assertEquals(CoachMoment.PRE_EVENT_FUEL, moment(c))
    }

    @Test fun preEventFuel_miss_whenMealAlreadyLogged() {
        val c = ctx(at(8, 0), meals = setOf(MealSlot.BREAKFAST), event = CalendarEventSignal(EventKind.EXAM, 60, 90))
        assertTrue(moment(c) != CoachMoment.PRE_EVENT_FUEL)
    }

    @Test fun preEventFuel_miss_whenEventTooFarOrTooClose() {
        for (minutes in listOf(20, 29, 91, 150)) {
            val c = ctx(at(8, 0), meals = emptySet(), event = CalendarEventSignal(EventKind.CLASS, minutes, 60))
            assertTrue("$minutes", moment(c) != CoachMoment.PRE_EVENT_FUEL)
        }
    }

    @Test fun preEventFuel_coversMeetings_butNotOtherEvents() {
        val meeting = ctx(at(12, 0), meals = emptySet(), event = CalendarEventSignal(EventKind.MEETING, 45, 60))
        val other = ctx(at(12, 0), meals = emptySet(), event = CalendarEventSignal(EventKind.OTHER, 45, 60))
        assertEquals(CoachMoment.PRE_EVENT_FUEL, moment(meeting))
        assertTrue(moment(other) != CoachMoment.PRE_EVENT_FUEL)
    }

    @Test fun heatHydration_hit() =
        assertEquals(CoachMoment.HEAT_HYDRATION, moment(ctx(at(14, 0), water = 200, temp = 33.0)))

    @Test fun heatHydration_waitsAWhileAfterADrink() {
        val justDrank = ctx(at(14, 0), water = 200, temp = 33.0, lastWaterAt = at(13, 50))
        assertTrue(moment(justDrank) != CoachMoment.HEAT_HYDRATION)
        assertTrue(CoachMomentSelector.select(justDrank).validUntilMs <= at(14, 35).toInstant().toEpochMilli())

        val later = ctx(at(14, 35), water = 200, temp = 33.0, lastWaterAt = at(13, 50))
        assertEquals(CoachMoment.HEAT_HYDRATION, moment(later))
    }

    @Test fun heatHydration_miss_whenCool() =
        assertEquals(CoachMoment.HYDRATION_GAP, moment(ctx(at(14, 0), water = 200, temp = 25.0)))

    @Test fun hydrationGap_hit() = assertEquals(CoachMoment.HYDRATION_GAP, moment(ctx(at(14, 0), water = 300)))

    @Test fun hydrationGap_miss_whenDrankRecently() {
        val c = ctx(at(14, 0), water = 300, lastWaterAt = at(13, 30))
        assertTrue(moment(c) != CoachMoment.HYDRATION_GAP)
    }

    @Test fun hydrationGap_miss_whenServerWaterIsAhead() {
        val c = ctx(at(14, 0), water = 300, serverAhead = true)
        assertTrue(moment(c) != CoachMoment.HYDRATION_GAP)
    }

    @Test fun hydrationGap_miss_whenOnTrack() {
        assertTrue(moment(ctx(at(14, 0), water = 1_500)) != CoachMoment.HYDRATION_GAP)
    }

    @Test fun hydrationGap_neverCountsTimeBeforeWaking() {
        // Water was last logged at 23:50 the night before; the gap runs from 06:30, not from 23:50.
        val c = ctx(at(7, 30), water = 0, lastWaterAt = at(23, 50, day.minusDays(1)))
        assertTrue(moment(c) != CoachMoment.HYDRATION_GAP)
        assertEquals(60, CoachMomentSelector.minutesSinceWater(c, CoachMomentSelector.awakeSpan(c.now, c.sleepWindow)))
    }

    @Test fun meals_hitAndMiss() {
        assertEquals(CoachMoment.MEAL_BREAKFAST, moment(ctx(at(7, 0), meals = emptySet())))
        assertEquals(CoachMoment.MEAL_LUNCH, moment(ctx(at(12, 0), meals = setOf(MealSlot.BREAKFAST))))
        assertEquals(CoachMoment.MEAL_DINNER, moment(ctx(at(18, 0), meals = setOf(MealSlot.LUNCH))))
        assertTrue(moment(ctx(at(18, 0), meals = setOf(MealSlot.DINNER))) != CoachMoment.MEAL_DINNER)
        assertTrue(moment(ctx(at(16, 0), meals = emptySet())) != CoachMoment.MEAL_DINNER)
    }

    @Test fun meals_skippedWhileMealCacheIsUnknown() {
        val c = ctx(at(18, 0), meals = emptySet(), mealsKnown = false)
        assertTrue(moment(c) != CoachMoment.MEAL_DINNER)
    }

    @Test fun lunchLoggedAt1320_withMealTypeLunch_stillCountsAsLunchForTheNextDay() {
        // The selector only sees the slots; 13:20 lunch means LUNCH is in the set, so 12:50 never nags again.
        val c = ctx(at(12, 50), meals = setOf(MealSlot.BREAKFAST, MealSlot.LUNCH))
        assertTrue(moment(c) != CoachMoment.MEAL_LUNCH)
    }

    @Test fun moveNudge_hitAndMiss() {
        assertEquals(CoachMoment.MOVE_NUDGE, moment(ctx(at(16, 0), steps = 1_000)))
        assertTrue(moment(ctx(at(16, 0), steps = 5_000)) != CoachMoment.MOVE_NUDGE)
        assertTrue(moment(ctx(at(13, 30), steps = 1_000)) != CoachMoment.MOVE_NUDGE)
    }

    @Test fun moveNudge_isIndoorWhenAirOrUvIsBad() {
        val pick = CoachMomentSelector.select(ctx(at(16, 0), steps = 1_000, warning = OutdoorWarning.HIGH_AQI))
        assertTrue(pick.facts.indoorOnly)
        assertEquals(OutdoorWarning.HIGH_AQI, pick.facts.outdoorWarning)
    }

    @Test fun morningBrief_hitAndMiss() {
        assertEquals(CoachMoment.MORNING_BRIEF, moment(ctx(at(6, 45), water = 0, waterTarget = 2_000)))
        assertTrue(moment(ctx(at(9, 45))) != CoachMoment.MORNING_BRIEF)
    }

    @Test fun dayRecap_hitAndMiss() {
        assertEquals(CoachMoment.DAY_RECAP, moment(ctx(at(20, 30))))
        assertTrue(moment(ctx(at(19, 45))) != CoachMoment.DAY_RECAP)
    }

    @Test fun steady_isTheDefault() = assertEquals(CoachMoment.STEADY, moment(ctx(at(10, 30))))

    @Test fun steady_whileAsleep() = assertEquals(CoachMoment.STEADY, moment(ctx(at(3, 0))))

    // ── priority between overlapping moments ─────────────────────────────────

    @Test fun bedtimeBeatsEverything() {
        val c = ctx(at(22, 30), water = 0, temp = 35.0, steps = 0, meals = emptySet())
        assertEquals(CoachMoment.BEDTIME_WINDDOWN, moment(c))
    }

    @Test fun preEventBeatsHeatAndHydration() {
        val c = ctx(
            at(8, 0), water = 0, temp = 35.0, meals = emptySet(),
            event = CalendarEventSignal(EventKind.CLASS, 60, 90),
        )
        assertEquals(CoachMoment.PRE_EVENT_FUEL, moment(c))
    }

    @Test fun heatBeatsPlainHydrationGapAndMeals() {
        assertEquals(CoachMoment.HEAT_HYDRATION, moment(ctx(at(12, 0), water = 100, temp = 34.0, meals = emptySet())))
    }

    @Test fun hydrationGapBeatsMeals() {
        assertEquals(CoachMoment.HYDRATION_GAP, moment(ctx(at(12, 0), water = 100, meals = emptySet())))
    }

    @Test fun mealBeatsMoveNudge() {
        assertEquals(CoachMoment.MEAL_DINNER, moment(ctx(at(18, 0), steps = 100, meals = emptySet())))
    }

    // ── bedtime past midnight ────────────────────────────────────────────────

    private val lateOwl = SleepWindow(LocalTime.of(0, 30), LocalTime.of(6, 30), SleepSource.ACCOUNT)

    @Test fun lateBedtime_at2359_isStillWindDown() =
        assertEquals(CoachMoment.BEDTIME_WINDDOWN, moment(ctx(at(23, 59), window = lateOwl)))

    @Test fun lateBedtime_at0001_isStillWindDown_ofTheSameCoachDay() =
        assertEquals(CoachMoment.BEDTIME_WINDDOWN, moment(ctx(at(0, 1, day.plusDays(1)), window = lateOwl)))

    @Test fun lateBedtime_at2330_isNotYet() =
        assertTrue(moment(ctx(at(23, 30), window = lateOwl)) != CoachMoment.BEDTIME_WINDDOWN)

    @Test fun lateBedtime_afterBedtime_isSteady() =
        assertEquals(CoachMoment.STEADY, moment(ctx(at(1, 0, day.plusDays(1)), window = lateOwl)))

    @Test fun lateBedtime_waterGapCountsFromYesterdaysWake() {
        // 00:10 after a 06:30 wake is awake time 17h40 in; the last drink at 22:00 is 2h10 ago.
        val c = ctx(at(0, 10, day.plusDays(1)), water = 1_000, lastWaterAt = at(22, 0), window = lateOwl)
        assertEquals(CoachMoment.BEDTIME_WINDDOWN, moment(c)) // wind-down still outranks the gap
    }

    // ── validUntil and facts ─────────────────────────────────────────────────

    @Test fun validUntil_isInTheFutureAndAtMostAnHourAway() {
        for (hour in 0..23) {
            val c = ctx(at(hour, 10))
            val pick = CoachMomentSelector.select(c)
            val now = c.now.toInstant().toEpochMilli()
            assertTrue("hour $hour", pick.validUntilMs > now)
            assertTrue("hour $hour", pick.validUntilMs - now <= 60 * 60_000L)
        }
    }

    @Test fun validUntil_isTheWindowEdge_whenCloserThanAnHour() {
        // 22:25 wind-down ends at bedtime 23:00 in 35 minutes.
        val c = ctx(at(22, 25))
        assertEquals(at(23, 0).toInstant().toEpochMilli(), CoachMomentSelector.select(c).validUntilMs)
    }

    @Test fun validUntil_followsTheWaterGapThreshold() {
        // Drank at 12:00 with a low total; at 13:00 the gap opens at 14:00 (one hour away, the cap).
        val c = ctx(at(13, 30), water = 100, lastWaterAt = at(12, 0))
        val until = CoachMomentSelector.select(c).validUntilMs
        assertTrue(until <= at(14, 0).toInstant().toEpochMilli())
    }

    @Test fun validUntil_includesEventBeginMs() {
        // Event starts in 20 minutes (past the 30-min PRE_EVENT_MIN_START window, closer than 60-min cap):
        // nextBoundary still wakes exactly at event.beginMs.
        val now = at(10, 0)
        val beginMs = now.plusMinutes(20).toInstant().toEpochMilli()
        val c = ctx(now, event = CalendarEventSignal(EventKind.EXAM, startsInMin = 20, durationMin = 60, beginMs = beginMs))
        assertEquals(beginMs, CoachMomentSelector.select(c).validUntilMs)
    }

    @Test fun facts_forHydrationGap_carryNumbersOnly() {
        val pick = CoachMomentSelector.select(ctx(at(14, 0), water = 300))
        assertEquals(300, pick.facts.waterMl)
        assertEquals(2_000, pick.facts.waterTargetMl)
        assertEquals(450, pick.facts.minutesSinceWater) // since 06:30 wake, never before
    }

    @Test fun facts_forDinner_includeKcalLeft() {
        val pick = CoachMomentSelector.select(ctx(at(18, 0), meals = emptySet(), kcalIn = 1_300.0, kcalTarget = 2_000))
        assertEquals(CoachMoment.MEAL_DINNER, pick.moment)
        assertEquals(700, pick.facts.kcalLeft)
    }

    @Test fun missingWeatherAndCalendar_stillPicksSomething() {
        val pick = CoachMomentSelector.select(ctx(at(10, 30), temp = null, event = null))
        assertEquals(CoachMoment.STEADY, pick.moment)
    }

    @Test fun everyMomentIsReachable() {
        val reached = mutableSetOf<CoachMoment>()
        val scenarios = listOf(
            ctx(at(22, 30)),
            ctx(at(8, 0), meals = emptySet(), event = CalendarEventSignal(EventKind.EXAM, 60, 60)),
            ctx(at(14, 0), water = 100, temp = 34.0),
            ctx(at(14, 0), water = 100),
            ctx(at(7, 0), meals = emptySet()),
            ctx(at(12, 0), meals = emptySet()),
            ctx(at(18, 0), meals = emptySet()),
            ctx(at(16, 0), steps = 100),
            ctx(at(6, 45)),
            ctx(at(20, 30)),
            ctx(at(10, 30)),
        )
        scenarios.forEach { reached += moment(it) }
        assertEquals(CoachMoment.entries.toSet(), reached)
    }
}
