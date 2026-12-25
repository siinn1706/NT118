package vn.uit.healthos.feature.meals

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalTime

class AnalysisDraftTest {

    /** Same shape as the server's `portion_options`. */
    private fun option(value: String, label: String, scale: Double) = buildJsonObject {
        put("value", JsonPrimitive(value))
        put("label", JsonPrimitive(label))
        put("scale", JsonPrimitive(scale))
        put("calories", JsonPrimitive(400.0 * scale))
        put("protein_g", JsonPrimitive(20.0 * scale))
    }

    private val result = NutritionResultDto(
        dishName = "Phở bò",
        calories = 400.0,
        proteinG = 20.0,
        carbsG = 50.0,
        fatG = 10.0,
        portionOptions = listOf(option("small", "Nhỏ", 0.75), option("large", "Lớn", 1.5)),
        ingredients = listOf(
            buildJsonObject {
                put("name", JsonPrimitive("Bánh phở"))
                put("grams", JsonPrimitive(200.0))
                put("kcal", JsonPrimitive(220.0))
            },
        ),
    )

    @Test
    fun choosingAPortionScalesMacrosAndIngredientsAlongWithCalories() {
        val draft = MealDraftMath.selectPortion(buildDraftFromResult("m1", null, result), 1)

        assertEquals("600", draft.caloriesText)
        assertEquals(30.0, draft.proteinG, 0.001)
        assertEquals(75.0, draft.carbsG, 0.001)
        assertEquals(15.0, draft.fatG, 0.001)
        assertEquals(300.0, draft.items.single().grams, 0.001)
        assertEquals(330.0, draft.items.single().calories, 0.001)
    }

    @Test
    fun missingMealTypeFollowsTheTimeOfDay() {
        fun typeAt(hour: Int) = buildDraftFromResult("m1", null, result, LocalTime.of(hour, 0)).mealType

        assertEquals(listOf("breakfast", "lunch", "dinner"), listOf(7, 12, 19).map(::typeAt))
    }

    @Test
    fun mealTypeFromTheServerIsKept() {
        val draft = buildDraftFromResult("m1", null, result.copy(mealType = "snack"), LocalTime.of(12, 0))

        assertEquals("snack", draft.mealType)
    }
}
