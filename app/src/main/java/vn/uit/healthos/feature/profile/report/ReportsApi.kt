package vn.uit.healthos.feature.profile.report

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okhttp3.ResponseBody
import retrofit2.Retrofit
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Streaming
import vn.uit.healthos.core.network.DataEnvelope
import javax.inject.Singleton

/** Report windows offered in the mobile 1-tap clinical PDF export dialog. */
enum class ReportPeriod(
    val apiValue: String,
    val days: Int,
) {
    SEVEN_DAYS(apiValue = "7d", days = 7),
    THIRTY_DAYS(apiValue = "30d", days = 30),
}

/**
 * Request body for `POST /v1/reports/export-pdf`.
 * Matches `ReportExportRequestBody` in `server/backend/app/schemas/report_export.py`.
 * Every field uses `@EncodeDefault(ALWAYS)` because the shared `Json` instance omits default values
 * while the server requires `sections` and defaults `locale` to `"en"`.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class ReportExportRequestBody(
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val period: String,
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val sections: List<String> = DEFAULT_SECTIONS,
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val locale: String = "vi",
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    @SerialName("include_sensitive")
    val includeSensitive: Boolean = false,
) {
    companion object {
        /** Matches `SUPPORTED_SECTIONS` in `server/backend/app/schemas/report_export.py`. */
        val DEFAULT_SECTIONS: List<String> = listOf(
            "vitals",
            "nutrition",
            "activity",
            "sleep",
            "bmi",
            "medication",
        )
    }
}

/**
 * Response payload from `POST /v1/reports/export-pdf` and `GET /v1/reports/export-pdf/{request_id}`.
 * Matches `ReportExportRequestDTO` in `server/backend/app/schemas/report_export.py`.
 */
@Serializable
data class ReportExportRequestDto(
    val id: String,
    val status: String,
    val period: String = "7d",
    val sections: List<String> = emptyList(),
    val locale: String = "vi",
    @SerialName("include_sensitive") val includeSensitive: Boolean = false,
    @SerialName("requested_at") val requestedAt: String? = null,
    @SerialName("completed_at") val completedAt: String? = null,
    @SerialName("expires_at") val expiresAt: String? = null,
    val bytes: Long? = null,
    val error: String? = null,
) {
    val isCompleted: Boolean get() = status.equals("completed", ignoreCase = true)
    val isFailed: Boolean get() = status.equals("failed", ignoreCase = true)
}

interface ReportsApi {
    @POST("v1/reports/export-pdf")
    suspend fun requestPdfExport(
        @Body body: ReportExportRequestBody,
    ): DataEnvelope<ReportExportRequestDto>

    @GET("v1/reports/export-pdf/{requestId}")
    suspend fun getPdfExportStatus(
        @Path("requestId") requestId: String,
    ): DataEnvelope<ReportExportRequestDto>

    @Streaming
    @GET("v1/reports/export-pdf/{requestId}/file")
    suspend fun downloadPdfFile(
        @Path("requestId") requestId: String,
    ): ResponseBody
}

@Module
@InstallIn(SingletonComponent::class)
object ReportsNetworkModule {
    @Provides
    @Singleton
    fun provideReportsApi(retrofit: Retrofit): ReportsApi = retrofit.create(ReportsApi::class.java)
}
