package vn.uit.healthos.feature.meals

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import vn.uit.healthos.core.network.ApiResult

class MealOutboxHandlerTest {

    private lateinit var server: MockWebServer
    private lateinit var api: MealsApi
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        api = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(MealsApi::class.java)
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun postsPayloadToMealsEndpointAndDeletesPendingRow() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(201)
                .setBody(
                    """{"data":{"id":"m-1","name":"Cơm tấm","status":"manual","logged_at":"2026-11-23T05:00:00Z"}}""",
                ),
        )
        val fakeDao = FakePendingMealDao()
        val handler = MealOutboxHandler(api, fakeDao, json)
        val payload = MealCreateOutboxPayload(
            localId = "loc-1",
            idempotencyKey = "idem-123",
            body = MealCreateBody(
                name = "Cơm tấm",
                mealType = "lunch",
                ingredients = listOf(MealCreateIngredientBody(ingredientName = "Cơm tấm", grams = 300.0, calories = 650.0)),
            ),
        )
        val payloadJson = json.encodeToString(MealCreateOutboxPayload.serializer(), payload)

        val result = handler.send(payloadJson)

        assertTrue(result is ApiResult.Success)
        val recorded = server.takeRequest()
        assertEquals("POST", recorded.method)
        assertEquals("/v1/meals", recorded.path)
        assertEquals("idem-123", recorded.getHeader("Idempotency-Key"))
        assertTrue(recorded.body.readUtf8().contains("Cơm tấm"))
        assertEquals(listOf("loc-1"), fakeDao.deletedIds)
    }

    private fun queuedPayloadJson(localId: String = "loc-1") = json.encodeToString(
        MealCreateOutboxPayload.serializer(),
        MealCreateOutboxPayload(
            localId = localId,
            idempotencyKey = "idem-$localId",
            body = MealCreateBody(name = "Phở bò", ingredients = listOf(MealCreateIngredientBody(ingredientName = "Phở bò", grams = 100.0))),
        ),
    )

    @Test
    fun permanentFailureRemovesPendingRowSoItIsNotStuck() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(422)
                .setBody("""{"error":{"code":"VALIDATION_ERROR","message":"Invalid"}}"""),
        )
        val fakeDao = FakePendingMealDao()

        val result = MealOutboxHandler(api, fakeDao, json).send(queuedPayloadJson())

        assertTrue(result is ApiResult.Failure)
        assertFalse((result as ApiResult.Failure).error.isRetryable)
        assertEquals(listOf("loc-1"), fakeDao.deletedIds)
    }

    @Test
    fun retryableFailureKeepsPendingRowForTheNextAttempt() = runTest {
        server.enqueue(MockResponse().setResponseCode(503))
        val fakeDao = FakePendingMealDao()

        val result = MealOutboxHandler(api, fakeDao, json).send(queuedPayloadJson())

        assertTrue(result is ApiResult.Failure)
        assertTrue((result as ApiResult.Failure).error.isRetryable)
        assertTrue(fakeDao.deletedIds.isEmpty())
    }

    @Test
    fun authFailures401And403KeepPendingRowUntilReauth() = runTest {
        for (code in listOf(401, 403)) {
            server.enqueue(
                MockResponse()
                    .setResponseCode(code)
                    .setBody("""{"error":{"code":"AUTH","message":"Auth required"}}"""),
            )
            val fakeDao = FakePendingMealDao()
            val result = MealOutboxHandler(api, fakeDao, json).send(queuedPayloadJson("loc-$code"))
            assertTrue("HTTP $code should return failure", result is ApiResult.Failure)
            assertTrue("HTTP $code must NOT delete pending_meals row", fakeDao.deletedIds.isEmpty())
        }
    }

    @Test
    fun onDroppedDeletesOrphanedPendingMealRow() = runTest {
        val fakeDao = FakePendingMealDao()
        var widgetsDirty = false
        val handler = MealOutboxHandler(api, fakeDao, json) { widgetsDirty = true }

        handler.onDropped(queuedPayloadJson("loc-orphan"))

        assertEquals(listOf("loc-orphan"), fakeDao.deletedIds)
        assertTrue(widgetsDirty)
    }

    @Test
    fun portionScalingAndRemoveItemKeepMacrosConsistentWithoutDrift() {
        val rice = EditableMealItem("i1", "Cơm", grams = 200.0, calories = 260.0, proteinG = 5.0, carbsG = 56.0, fatG = 0.5)
        val pork = EditableMealItem("i2", "Sườn", grams = 100.0, calories = 240.0, proteinG = 25.0, carbsG = 4.0, fatG = 14.0)
        val draft = AnalysisDraftUi(
            mealId = "m1",
            photoPreview = null,
            dishName = "Cơm tấm",
            caloriesText = "500",
            proteinG = 30.0,
            carbsG = 60.0,
            fatG = 14.5,
            portionOptions = listOf(
                PortionOptionUi("Nhỏ", 250.0, 0.5),
                PortionOptionUi("Vừa", 500.0, 1.0),
                PortionOptionUi("Lớn", 750.0, 1.5),
            ),
            items = listOf(rice, pork),
        )

        val small = MealDraftMath.selectPortion(draft, 0)
        assertEquals("250", small.caloriesText)
        assertEquals(15.0, small.proteinG, 0.01)
        assertEquals(30.0, small.carbsG, 0.01)
        assertEquals(7.25, small.fatG, 0.01)
        assertEquals(100.0, small.items[0].grams, 0.01)
        assertEquals(130.0, small.items[0].calories, 0.01)

        // Switching 0.5x -> 1.5x multiplies from the 1.0x base snapshot, not the 0.5x scaled values.
        val large = MealDraftMath.selectPortion(small, 2)
        assertEquals("750", large.caloriesText)
        assertEquals(45.0, large.proteinG, 0.01)
        assertEquals(90.0, large.carbsG, 0.01)
        assertEquals(21.75, large.fatG, 0.01)
        assertEquals(300.0, large.items[0].grams, 0.01)

        // Removing an item subtracts its scaled macros and clears portion chip selection.
        val afterRemove = MealDraftMath.removeDraftItem(large, "i2")
        assertEquals(-1, afterRemove.selectedPortionIndex)
        assertEquals(1, afterRemove.items.size)
        assertEquals(7.5, afterRemove.proteinG, 0.01)
        assertEquals(84.0, afterRemove.carbsG, 0.01)
        assertEquals(0.75, afterRemove.fatG, 0.01)
        assertEquals("390", afterRemove.caloriesText)

        // Manual entry proportional calorie scaling keeps macros aligned with edited kcal.
        val scaledManual = MealDraftMath.scaleItemsToCalories(listOf(rice), 520.0)
        assertEquals(400.0, scaledManual.single().grams, 0.01)
        assertEquals(10.0, scaledManual.single().proteinG, 0.01)
        assertEquals(112.0, scaledManual.single().carbsG, 0.01)
    }

    @Test
    fun manualItemGramEditingIgnoresZeroAndPreservesRatioAcrossDecimals() {
        val rice = EditableMealItem("i1", "Cơm", grams = 200.0, calories = 260.0, proteinG = 5.0, carbsG = 56.0, fatG = 0.5)

        // Direct scaleItemToGrams with <= 0 must not corrupt grams to 0 while keeping stale calories.
        val unchangedZero = MealDraftMath.scaleItemToGrams(rice, 0.0)
        assertEquals(rice, unchangedZero)
        assertEquals(rice, MealDraftMath.scaleItemToGrams(rice, -10.0))

        // Typing "0", "0.", or "" mid-edit returns null so items & manualBaseItems stay intact.
        var items = listOf(rice)
        var baseItems = listOf(rice)
        assertEquals(null, MealDraftMath.updateManualItemGrams(items, baseItems, "i1", ""))
        assertEquals(null, MealDraftMath.updateManualItemGrams(items, baseItems, "i1", "0"))
        assertEquals(null, MealDraftMath.updateManualItemGrams(items, baseItems, "i1", "0."))

        // Completing "0.5" scales proportionally from the intact snapshot, and then "50" scales accurately.
        val halfGram = MealDraftMath.updateManualItemGrams(items, baseItems, "i1", "0.5")!!
        assertEquals(0.5, halfGram.single().grams, 0.001)
        assertEquals(0.65, halfGram.single().calories, 0.001)
        assertEquals(0.0125, halfGram.single().proteinG, 0.0001)
        items = halfGram
        baseItems = halfGram

        val fiftyGrams = MealDraftMath.updateManualItemGrams(items, baseItems, "i1", "50")!!
        assertEquals(50.0, fiftyGrams.single().grams, 0.01)
        assertEquals(65.0, fiftyGrams.single().calories, 0.01)
        assertEquals(1.25, fiftyGrams.single().proteinG, 0.01)
        assertEquals(14.0, fiftyGrams.single().carbsG, 0.01)
        assertEquals(0.125, fiftyGrams.single().fatG, 0.001)
    }

    @Test
    fun queuedDeleteTreatsAlreadyDeletedMealAsDone() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(404)
                .setBody("""{"error":{"code":"NOT_FOUND","message":"Meal not found."}}"""),
        )
        val payloadJson = json.encodeToString(MealDeleteOutboxPayload.serializer(), MealDeleteOutboxPayload("m-9"))

        val result = MealDeleteOutboxHandler(api, json).send(payloadJson)

        assertTrue(result is ApiResult.Success)
        val recorded = server.takeRequest()
        assertEquals("DELETE", recorded.method)
        assertEquals("/v1/meals/m-9", recorded.path)
    }

    @Test
    fun queuedDeleteRetriesWhenServerIsDown() = runTest {
        server.enqueue(MockResponse().setResponseCode(500))
        val payloadJson = json.encodeToString(MealDeleteOutboxPayload.serializer(), MealDeleteOutboxPayload("m-9"))

        val result = MealDeleteOutboxHandler(api, json).send(payloadJson)

        assertTrue(result is ApiResult.Failure)
        assertTrue((result as ApiResult.Failure).error.isRetryable)
    }

    @Test
    fun decodesLegacyOutboxPayloadWithoutGramsAndEncodesDefault100Grams() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(201)
                .setBody(
                    """{"data":{"id":"m-legacy","name":"Phở bò","status":"manual","logged_at":"2026-11-23T05:00:00Z"}}""",
                ),
        )
        val fakeDao = FakePendingMealDao()
        val handler = MealOutboxHandler(api, fakeDao, json)
        val legacyPayloadJson = """
            {
              "localId": "loc-legacy",
              "idempotencyKey": "idem-legacy",
              "body": {
                "name": "Phở bò",
                "ingredients": [
                  {
                    "ingredient_name": "Phở bò",
                    "calories": 420.0
                  }
                ]
              }
            }
        """.trimIndent()

        val result = handler.send(legacyPayloadJson)

        assertTrue(result is ApiResult.Success)
        assertEquals(listOf("loc-legacy"), fakeDao.deletedIds)
        val recorded = server.takeRequest()
        val sentBody = json.parseToJsonElement(recorded.body.readUtf8()).jsonObject
        val ingredients = sentBody["ingredients"]!!.jsonArray
        assertEquals(100.0, ingredients[0].jsonObject["grams"]!!.jsonPrimitive.double, 0.0)
    }

    private class FakePendingMealDao : PendingMealDao {
        val deletedIds = mutableListOf<String>()
        override fun observeForDate(date: String): Flow<List<PendingMealEntity>> = flowOf(emptyList())
        override suspend fun upsert(entity: PendingMealEntity) = Unit
        override suspend fun deleteById(localId: String) {
            deletedIds.add(localId)
        }
    }
}
