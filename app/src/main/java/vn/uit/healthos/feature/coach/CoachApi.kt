package vn.uit.healthos.feature.coach

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import retrofit2.Retrofit
import retrofit2.http.Body
import retrofit2.http.POST
import vn.uit.healthos.core.network.DataEnvelope
import javax.inject.Singleton

/**
 * Body of `POST v1/coach/nudge`. The server rejects unknown fields, and [CoachFacts] holds only numbers, flags and
 * enums, so no calendar title or other free text can be sent.
 */
@Serializable
data class CoachNudgeRequestDto(
    val moment: CoachMoment,
    val locale: String,
    @SerialName("local_datetime") val localDatetime: String,
    @SerialName("valid_until") val validUntil: String,
    val facts: CoachFacts,
)

@Serializable
data class CoachNudgeResponseDto(
    val moment: CoachMoment,
    val title: String,
    val body: String,
    val action: String = "none",
    val source: String = "rule",
    @SerialName("expires_at") val expiresAt: String? = null,
    val disclaimer: String = "",
)

interface CoachApi {
    @POST("v1/coach/nudge")
    suspend fun nudge(@Body body: CoachNudgeRequestDto): DataEnvelope<CoachNudgeResponseDto>
}

@Module
@InstallIn(SingletonComponent::class)
object CoachNetworkModule {
    @Provides
    @Singleton
    fun provideCoachApi(retrofit: Retrofit): CoachApi = retrofit.create(CoachApi::class.java)
}
