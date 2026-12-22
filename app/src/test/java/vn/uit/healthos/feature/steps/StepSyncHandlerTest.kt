package vn.uit.healthos.feature.steps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.uit.healthos.core.network.ApiError
import vn.uit.healthos.core.network.ApiResult
import vn.uit.healthos.core.network.DataEnvelope

class StepSyncHandlerTest {

    @Test
    fun cleanIngestIsSuccess() {
        assertEquals(ApiResult.Success(Unit), ingestOutcome(HealthIngestResultDto(inserted = 1)))
    }

    @Test
    fun rowErrorKeepsTheItemQueuedForRetry() {
        val outcome = ingestOutcome(
            HealthIngestResultDto(errors = listOf(HealthIngestErrorRowDto("steps-1", "UPSERT_FAILED"))),
        )

        assertTrue(outcome is ApiResult.Failure)
        val error = (outcome as ApiResult.Failure).error
        assertEquals("UPSERT_FAILED", error.code)
        assertTrue(error.isRetryable)
    }

    @Test
    fun ingestCallWithRowErrorsIsAFailureForEveryCaller() {
        // Heart-rate uploads use the same mapping, so a row the server did not save is not reported as uploaded.
        val response: ApiResult<DataEnvelope<HealthIngestResultDto>> = ApiResult.Success(
            DataEnvelope(HealthIngestResultDto(errors = listOf(HealthIngestErrorRowDto("hr-1", "UPSERT_FAILED")))),
        )
        assertTrue(response.toIngestOutcome() is ApiResult.Failure)

        val offline = ApiResult.Failure(ApiError(ApiError.NETWORK, "offline"))
        assertEquals(offline, offline.toIngestOutcome())
    }
}
