package vn.uit.healthos.feature.auth

import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import retrofit2.Retrofit
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Query
import retrofit2.http.Tag
import vn.uit.healthos.core.network.AuthTokenDto
import vn.uit.healthos.core.network.DataEnvelope
import vn.uit.healthos.core.network.SessionReplacement
import javax.inject.Singleton

@Serializable
data class LoginBody(
    val identifier: String,
    val password: String,
)

@Serializable
data class GoogleSignInBody(
    @SerialName("id_token") val idToken: String,
    val nonce: String,
)

@Serializable
data class MfaLoginRequiredDto(
    @SerialName("mfa_required") val mfaRequired: Boolean = true,
    @SerialName("challenge_id") val challengeId: String,
    @SerialName("expires_in_seconds") val expiresInSeconds: Int,
)

@Serializable
data class MfaLoginVerifyBody(
    @SerialName("challenge_id") val challengeId: String,
    val code: String,
)

@Serializable
data class RequestOtpBody(
    val email: String,
    val purpose: String,
    val name: String? = null,
    val username: String? = null,
    val password: String? = null,
)

@Serializable
data class OtpRequestedDto(
    val delivery: String = "email",
    @SerialName("expires_in_seconds") val expiresInSeconds: Int = 300,
    val otp: String? = null,
)

@Serializable
data class VerifyOtpBody(
    val email: String,
    val purpose: String,
    val code: String,
    val password: String? = null,
)

@Serializable
data class OtpVerifiedDto(
    val email: String,
    @SerialName("next_step") val nextStep: String,
    @SerialName("reset_token") val resetToken: String? = null,
)

@Serializable
data class ResetPasswordBody(
    val email: String,
    @SerialName("new_password") val newPassword: String,
    @SerialName("reset_token") val resetToken: String,
)

@Serializable
data class ChangePasswordBody(
    @SerialName("current_password") val currentPassword: String,
    @SerialName("new_password") val newPassword: String,
)

@Serializable
data class LogoutBody(
    @SerialName("refresh_token") val refreshToken: String? = null,
)

@Serializable
data class AvailabilityDto(
    val available: Boolean,
)

/** Short-lived ticket that authenticates the realtime socket's first frame. */
@Serializable
data class WsTicketDto(
    @SerialName("ws_ticket") val wsTicket: String,
    @SerialName("expires_in_seconds") val expiresInSeconds: Int = 0,
)

interface AuthApi {
    @POST("v1/auth/login")
    suspend fun login(@Body body: LoginBody): DataEnvelope<JsonElement>

    /** Signs in, or creates the account on first use; answers like [login]. */
    @POST("v1/auth/google")
    suspend fun loginWithGoogle(@Body body: GoogleSignInBody): DataEnvelope<JsonElement>

    @POST("v1/auth/login/mfa")
    suspend fun loginMfa(@Body body: MfaLoginVerifyBody): DataEnvelope<AuthTokenDto>

    @POST("v1/auth/request-otp")
    suspend fun requestOtp(@Body body: RequestOtpBody): DataEnvelope<OtpRequestedDto>

    @POST("v1/auth/verify-otp")
    suspend fun verifyOtp(@Body body: VerifyOtpBody): DataEnvelope<JsonElement>

    @POST("v1/auth/reset-password")
    suspend fun resetPassword(@Body body: ResetPasswordBody): DataEnvelope<JsonElement>

    /** Returns a fresh token pair for this device; every other session is signed out. */
    @POST("v1/auth/change-password")
    suspend fun changePassword(
        @Body body: ChangePasswordBody,
        @Tag tag: SessionReplacement,
    ): DataEnvelope<AuthTokenDto>

    /** Cancels a pending deletion. [bearer] carries the single-use restore ticket from the refused sign-in. */
    @POST("v1/users/me/restore")
    suspend fun restoreAccount(@Header("Authorization") bearer: String): DataEnvelope<JsonElement>

    @POST("v1/auth/logout")
    suspend fun logout(@Body body: LogoutBody): DataEnvelope<JsonElement>

    @GET("v1/auth/check-email")
    suspend fun checkEmail(@Query("email") email: String): AvailabilityDto

    @GET("v1/auth/check-username")
    suspend fun checkUsername(@Query("username") username: String): AvailabilityDto

    @GET("v1/auth/ws-ticket")
    suspend fun wsTicket(): DataEnvelope<WsTicketDto>
}

@Module
@InstallIn(SingletonComponent::class)
object AuthNetworkModule {
    @Provides
    @Singleton
    fun provideAuthApi(retrofit: Retrofit): AuthApi = retrofit.create(AuthApi::class.java)
}

@Module
@InstallIn(SingletonComponent::class)
abstract class AuthBindModule {
    @Binds
    @Singleton
    abstract fun bindAuthRepository(impl: NetworkAuthRepository): AuthRepository
}
