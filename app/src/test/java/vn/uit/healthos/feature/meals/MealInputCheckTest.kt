package vn.uit.healthos.feature.meals

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import vn.uit.healthos.R

class MealInputCheckTest {

    private fun item(grams: Double = 100.0, calories: Double = 120.0) =
        EditableMealItem(id = "1", name = "Cơm", grams = grams, calories = calories)

    @Test
    fun blankFieldsAreRefusedInsteadOfBeingSavedAsZero() {
        assertEquals(R.string.meals_error_name_required, mealInputError(name = "  ", caloriesText = "300"))
        assertEquals(R.string.meals_error_calories_required, mealInputError(name = "Phở", caloriesText = ""))
        assertEquals(R.string.meals_error_calories_required, mealInputError(name = "Phở", caloriesText = "."))
    }

    @Test
    fun aMealWithoutCaloriesIsAllowedWhenTheUserSaysSo() {
        assertNull(mealInputError(name = "Trà đá", caloriesText = "0"))
    }

    @Test
    fun valuesTheServerWouldRefuseAreCaughtFirst() {
        assertEquals(R.string.meals_error_name_too_long, mealInputError(name = "a".repeat(101), caloriesText = "300"))
        assertEquals(R.string.meals_error_calories_too_high, mealInputError(name = "Phở", caloriesText = "10001"))
        assertEquals(
            R.string.meals_error_item_too_large,
            mealInputError(name = "Phở", caloriesText = "300", items = listOf(item(grams = 5001.0))),
        )
        assertEquals(
            R.string.meals_error_notes_too_long,
            mealInputError(name = "Phở", caloriesText = "300", notes = "a".repeat(501)),
        )
        assertNull(
            mealInputError(
                name = "a".repeat(100),
                caloriesText = "10000",
                items = listOf(item(grams = 5000.0, calories = 10000.0)),
                notes = "a".repeat(500),
            ),
        )
    }

    @Test
    fun aCommaIsADecimalPointInGrams() {
        val items = listOf(item(grams = 100.0, calories = 200.0))
        val scaled = MealDraftMath.updateManualItemGrams(items, items, id = "1", gramsText = "12,5")!!.single()
        assertEquals(12.5, scaled.grams, 0.001)
        assertEquals(25.0, scaled.calories, 0.001)
    }
}
