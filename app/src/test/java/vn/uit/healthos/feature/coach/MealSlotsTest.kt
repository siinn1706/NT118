package vn.uit.healthos.feature.coach

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.uit.healthos.core.data.db.Snapshot
import vn.uit.healthos.feature.meals.MealResponseDto
import vn.uit.healthos.feature.meals.NutritionResultDto
import vn.uit.healthos.feature.meals.PendingMealEntity
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

class MealSlotsTest {
    private val zone = ZoneId.of("Asia/Ho_Chi_Minh")
    private val today = LocalDate.of(2026, 12, 14)

    /** [hour]:[minute] local time on [date] as the UTC ISO string the server returns. */
    private fun iso(hour: Int, minute: Int = 0, date: LocalDate = today) =
        date.atTime(hour, minute).atZone(zone).toInstant().toString()

    private fun meal(type: String?, hour: Int, minute: Int = 0, date: LocalDate = today) = MealResponseDto(
        id = "m$hour$minute", name = "x", loggedAt = iso(hour, minute, date),
        nutritionResult = NutritionResultDto(mealType = type),
    )

    @Test fun mealTypeWinsOverTheClock() {
        // A lunch logged late at 13:20 is still lunch; a dinner logged at 16:00 is dinner.
        assertEquals(MealSlot.LUNCH, MealSlots.slotOf("lunch", LocalTime.of(13, 20)))
        assertEquals(MealSlot.DINNER, MealSlots.slotOf("Dinner", LocalTime.of(16, 0)))
        assertEquals(MealSlot.BREAKFAST, MealSlots.slotOf("breakfast", LocalTime.of(11, 0)))
    }

    @Test fun snackOrMissingTypeFallsBackToTheHour() {
        assertEquals(MealSlot.BREAKFAST, MealSlots.slotOf(null, LocalTime.of(8, 0)))
        assertEquals(MealSlot.LUNCH, MealSlots.slotOf("snack", LocalTime.of(12, 0)))
        assertEquals(MealSlot.DINNER, MealSlots.slotOf("", LocalTime.of(19, 0)))
    }

    @Test fun onlyTodaysMealsCount() {
        val meals = listOf(meal("lunch", 13, 20), meal("dinner", 19, date = today.minusDays(1)))
        assertEquals(setOf(MealSlot.LUNCH), MealSlots.loggedToday(meals, emptyList(), today, zone))
    }

    @Test fun pendingMealsAreIncluded() {
        val pending = listOf(
            PendingMealEntity("p1", "x", 300.0, "breakfast", today.toString(), iso(7, 30)),
        )
        assertEquals(setOf(MealSlot.BREAKFAST), MealSlots.loggedToday(emptyList(), pending, today, zone))
    }

    @Test fun cacheIsKnownOnlyWhenConfirmedToday() {
        val at = { date: LocalDate -> date.atTime(8, 0).atZone(zone).toInstant().toEpochMilli() }
        assertTrue(MealSlots.isKnown(Snapshot(emptyList(), at(today)), today, zone))
        assertFalse(MealSlots.isKnown(Snapshot(emptyList(), at(today.minusDays(1))), today, zone))
        assertFalse(MealSlots.isKnown(null, today, zone))
    }
}
