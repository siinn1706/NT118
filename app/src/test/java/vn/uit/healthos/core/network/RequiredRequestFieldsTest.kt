package vn.uit.healthos.core.network

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test
import vn.uit.healthos.feature.meals.MealCreateBody
import vn.uit.healthos.feature.meals.MealCreateIngredientBody
import vn.uit.healthos.feature.safety.EmergencyShareTokenCreateBody
import vn.uit.healthos.feature.steps.DeviceConnectBody
import vn.uit.healthos.feature.steps.DevicePermissionsBody
import vn.uit.healthos.feature.steps.HealthIngestBatch
import vn.uit.healthos.feature.steps.HealthRecordIn

/**
 * The app's Json leaves out every property equal to its Kotlin default. Fields the server requires, or whose server
 * default differs, must still reach the wire even when they hold the usual value.
 */
class RequiredRequestFieldsTest {

    private val json = NetworkModule.provideJson()

    private inline fun <reified T> encode(value: T): JsonObject =
        json.parseToJsonElement(json.encodeToString(value)).jsonObject

    @Test
    fun `manual meal ingredient always sends grams`() {
        val body = encode(
            MealCreateBody(
                name = "Com ga",
                ingredients = listOf(MealCreateIngredientBody(ingredientName = "Com ga", grams = 100.0, calories = 650.0)),
            ),
        )
        val ingredient = body.getValue("ingredients").jsonArray.single().jsonObject
        assertEquals(100.0, ingredient.getValue("grams").jsonPrimitive.content.toDouble(), 0.0)
    }

    @Test
    fun `device registration always sends provider and scopes`() {
        val body = encode(
            DeviceConnectBody(
                provider = "health_connect",
                externalAccountId = "account",
                scopes = listOf("Steps", "HeartRate"),
            ),
        )
        assertEquals("health_connect", body.getValue("provider").jsonPrimitive.content)
        assertEquals(listOf("Steps", "HeartRate"), body.getValue("scopes").jsonArray.map { it.jsonPrimitive.content })
    }

    @Test
    fun `health record always sends its source app`() {
        val body = encode(
            HealthIngestBatch(
                provider = "health_connect",
                records = listOf(
                    HealthRecordIn(
                        externalId = "water-1",
                        metricType = "hydration_ml",
                        value = 250.0,
                        unit = "ml",
                        recordedAt = "2026-12-08T03:00:00Z",
                        sourceApp = "vn.uit.healthos",
                    ),
                ),
            ),
        )
        val record = body.getValue("records").jsonArray.single().jsonObject
        assertEquals("vn.uit.healthos", record.getValue("source_app").jsonPrimitive.content)
    }

    @Test
    fun `emergency token request always sends the completeness acknowledgement`() {
        val acked = encode(EmergencyShareTokenCreateBody(label = "app", acknowledgeLowCompleteness = true))
        assertEquals("true", acked.getValue("acknowledge_low_completeness").jsonPrimitive.content)

        val unacked = encode(EmergencyShareTokenCreateBody(label = "app", acknowledgeLowCompleteness = false))
        assertEquals("false", unacked.getValue("acknowledge_low_completeness").jsonPrimitive.content)
    }

    @Test
    fun `device permissions patch always sends scopes even when empty`() {
        val empty = encode(DevicePermissionsBody(scopes = emptyList()))
        assertEquals(emptyList<String>(), empty.getValue("scopes").jsonArray.map { it.jsonPrimitive.content })

        val granted = encode(DevicePermissionsBody(scopes = listOf("Steps", "HeartRate", "SleepSession")))
        assertEquals(
            listOf("Steps", "HeartRate", "SleepSession"),
            granted.getValue("scopes").jsonArray.map { it.jsonPrimitive.content },
        )
    }
}
