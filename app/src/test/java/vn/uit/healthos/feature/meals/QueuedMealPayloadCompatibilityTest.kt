package vn.uit.healthos.feature.meals

import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test
import vn.uit.healthos.core.network.NetworkModule

/**
 * Meals queued offline are stored as JSON with the app's Json, which leaves out properties equal to their default.
 * Payloads written by older versions therefore have no grams for a 100 g portion and must keep decoding.
 */
class QueuedMealPayloadCompatibilityTest {

    private val json = NetworkModule.provideJson()

    @Test
    fun `queued payload without grams decodes as a 100 g portion`() {
        val stored = """
            {"localId":"loc-1","idempotencyKey":"idem-1",
             "body":{"name":"Com ga","ingredients":[{"ingredient_name":"Com ga","calories":650.0}]}}
        """.trimIndent()

        val payload = json.decodeFromString(MealCreateOutboxPayload.serializer(), stored)

        assertEquals(100.0, payload.body.ingredients.single().grams, 0.0)
    }

    @Test
    fun `default grams are still written to the request`() {
        val body = MealCreateBody(
            name = "Com ga",
            ingredients = listOf(MealCreateIngredientBody(ingredientName = "Com ga", calories = 650.0)),
        )

        val encoded = json.parseToJsonElement(json.encodeToString(MealCreateBody.serializer(), body)).jsonObject
        val ingredient = encoded.getValue("ingredients").jsonArray.single().jsonObject

        assertEquals(100.0, ingredient.getValue("grams").jsonPrimitive.content.toDouble(), 0.0)
    }
}
