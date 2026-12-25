package vn.uit.healthos.feature.safety

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.uit.healthos.core.network.ApiError
import vn.uit.healthos.core.network.ApiResult
import vn.uit.healthos.core.network.DataEnvelope

class SosOutboxHandlerTest {

    private val json = Json { ignoreUnknownKeys = true }

    private fun samplePayloadJson(): String = json.encodeToString(
        SosEmailRequestBody.serializer(),
        SosEmailRequestBody(
            trigger = "manual",
            occurredAt = "2026-12-08T10:00:00Z",
            clientEventId = "event-1",
        ),
    )

    private class FakeSosApi(
        private val result: SosEmailResultDto,
    ) : SosApi {
        override suspend fun getEmergencyProfile(): DataEnvelope<EmergencyProfileOwnerViewDto> = error("unused")
        override suspend fun patchEmergencyProfile(body: EmergencyProfileUpdateBody): DataEnvelope<EmergencyProfileOwnerViewDto> =
            error("unused")
        override suspend fun mintToken(body: EmergencyShareTokenCreateBody): DataEnvelope<EmergencyShareTokenWithSecretDto> =
            error("unused")
        override suspend fun listTokens(): DataEnvelope<List<EmergencyShareTokenDto>> = error("unused")
        override suspend fun revokeToken(tokenId: String): DataEnvelope<List<EmergencyShareTokenDto>> = error("unused")
        override suspend fun sendSosEmail(body: SosEmailRequestBody) = DataEnvelope(result)
        override suspend fun getSosDelivery(eventId: String): DataEnvelope<SosDeliveryReportDto> = error("unused")
    }

    @Test
    fun missingEndpointStaysQueued() {
        val notFound = ApiError(code = "HTTP_404", message = "Not Found", httpStatus = 404)
        assertFalse(notFound.isRetryable)

        val mapped = retryWhileEndpointMissing(notFound)
        assertTrue(mapped.isRetryable)
        assertEquals(404, mapped.httpStatus)
    }

    @Test
    fun otherErrorsPassThroughUnchanged() {
        val badRequest = ApiError(code = "VALIDATION_ERROR", message = "bad", httpStatus = 422)
        assertSame(badRequest, retryWhileEndpointMissing(badRequest))
        assertFalse(retryWhileEndpointMissing(badRequest).isRetryable)

        val serverError = ApiError(code = "HTTP_503", message = "down", httpStatus = 503)
        assertSame(serverError, retryWhileEndpointMissing(serverError))
    }

    @Test
    fun resultDtoDeserializesOptionalDelivery() {
        val unavailable = json.decodeFromString(
            SosEmailResultDto.serializer(),
            """{"emailed":0,"skipped_no_email":1,"delivery":"unavailable"}""",
        )
        assertEquals(0, unavailable.emailed)
        assertEquals(1, unavailable.skippedNoEmail)
        assertEquals("unavailable", unavailable.delivery)

        val queued = json.decodeFromString(
            SosEmailResultDto.serializer(),
            """{"emailed":2,"skipped_no_email":0,"delivery":"queued"}""",
        )
        assertEquals("queued", queued.delivery)

        val legacy = json.decodeFromString(
            SosEmailResultDto.serializer(),
            """{"emailed":1,"skipped_no_email":0}""",
        )
        assertNull(legacy.delivery)
    }

    @Test
    fun handlerReportsUnavailableAndQueuedDeliveries() = runTest {
        var reported: Pair<String, SosEmailDelivery>? = null
        val unavailableHandler = SosOutboxHandler(
            sosApi = FakeSosApi(SosEmailResultDto(emailed = 0, delivery = "unavailable")),
            json = json,
            onDeliveryReported = { id, delivery -> reported = id to delivery },
        )
        assertEquals(ApiResult.Success(Unit), unavailableHandler.send(samplePayloadJson()))
        assertEquals("event-1" to SosEmailDelivery.UNAVAILABLE, reported)

        val queuedHandler = SosOutboxHandler(
            sosApi = FakeSosApi(SosEmailResultDto(emailed = 2, delivery = "queued")),
            json = json,
            onDeliveryReported = { id, delivery -> reported = id to delivery },
        )
        assertEquals(ApiResult.Success(Unit), queuedHandler.send(samplePayloadJson()))
        assertEquals("event-1" to SosEmailDelivery.QUEUED, reported)

        val legacyHandler = SosOutboxHandler(
            sosApi = FakeSosApi(SosEmailResultDto(emailed = 1, delivery = null)),
            json = json,
            onDeliveryReported = { id, delivery -> reported = id to delivery },
        )
        assertEquals(ApiResult.Success(Unit), legacyHandler.send(samplePayloadJson()))
        assertEquals("event-1" to SosEmailDelivery.QUEUED, reported)
    }

    @Test
    fun droppedAlertMarksEmailUndelivered() = runTest {
        var reported: Pair<String, SosEmailDelivery>? = null
        val handler = SosOutboxHandler(
            sosApi = FakeSosApi(SosEmailResultDto(emailed = 0)),
            json = json,
            onDeliveryReported = { id, delivery -> reported = id to delivery },
        )

        handler.onDropped(samplePayloadJson())
        assertEquals("event-1" to SosEmailDelivery.UNAVAILABLE, reported)
    }

    @Test
    fun droppedUnreadablePayloadReportsNothing() = runTest {
        var reported: Pair<String, SosEmailDelivery>? = null
        val handler = SosOutboxHandler(
            sosApi = FakeSosApi(SosEmailResultDto(emailed = 0)),
            json = json,
            onDeliveryReported = { id, delivery -> reported = id to delivery },
        )

        handler.onDropped("not json")
        assertNull(reported)
    }
}
