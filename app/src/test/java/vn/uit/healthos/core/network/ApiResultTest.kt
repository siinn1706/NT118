package vn.uit.healthos.core.network

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response
import java.io.IOException

class ApiResultTest {

    private val json = Json { ignoreUnknownKeys = true }

    private fun httpError(code: Int, body: String) =
        HttpException(Response.error<Any>(code, body.toResponseBody("application/json".toMediaType())))

    @Test
    fun `core error envelope is mapped to ApiError`() = runTest {
        val result = apiCall(json) {
            throw httpError(
                422,
                """{"error":{"code":"VALIDATION_ERROR","message":"Invalid","field_errors":{"email":"required"}}}""",
            )
        }

        val error = (result as ApiResult.Failure).error
        assertEquals("VALIDATION_ERROR", error.code)
        assertEquals("Invalid", error.message)
        assertEquals(422, error.httpStatus)
        assertEquals(mapOf("email" to "required"), error.fieldErrors)
        assertEquals(false, error.isRetryable)
    }

    @Test
    fun `non-envelope error body falls back to http code`() = runTest {
        val error = (apiCall(json) { throw httpError(502, "<html>bad gateway</html>") } as ApiResult.Failure).error

        assertEquals("HTTP_502", error.code)
        assertTrue(error.isRetryable)
    }

    @Test
    fun `io failure is a retryable network error`() = runTest {
        val error = (apiCall(json) { throw IOException("timeout") } as ApiResult.Failure).error

        assertTrue(error.isNetwork)
        assertTrue(error.isRetryable)
    }

    @Test
    fun `object and string error details are preserved`() = runTest {
        val conflict = apiCall(json) {
            throw httpError(
                409,
                """{"error":{"code":"INSUFFICIENT_PROFILE","message":"Incomplete","details":{"completeness_score":25,"missing_critical_fields":["blood_type","allergies"]}}}""",
            )
        } as ApiResult.Failure

        assertEquals("INSUFFICIENT_PROFILE", conflict.error.code)
        assertEquals(409, conflict.error.httpStatus)
        val missing = conflict.error.details?.jsonObject?.get("missing_critical_fields")?.jsonArray
            ?.map { it.jsonPrimitive.content }
        assertEquals(listOf("blood_type", "allergies"), missing)

        val stringDetail = apiCall(json) {
            throw httpError(429, """{"error":{"code":"RATE_LIMITED","message":"Slow down","details":"retry_after_s=60"}}""")
        } as ApiResult.Failure

        assertEquals("RATE_LIMITED", stringDetail.error.code)
        assertEquals(JsonPrimitive("retry_after_s=60"), stringDetail.error.details)
    }

    @Test
    fun `json structure exceptions are mapped to parse errors`() = runTest {
        val illegalArg = apiCall(json) {
            throw IllegalArgumentException("Element JsonNull is not a JsonObject")
        } as ApiResult.Failure
        assertEquals(ApiError.PARSE, illegalArg.error.code)

        val illegalState = apiCall(json) {
            throw IllegalStateException("Unexpected payload")
        } as ApiResult.Failure
        assertEquals(ApiError.PARSE, illegalState.error.code)
    }
}
