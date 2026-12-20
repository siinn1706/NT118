package vn.uit.healthos.feature.steps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.uit.healthos.core.network.ApiResult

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
}
