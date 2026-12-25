package vn.uit.healthos.feature.auth

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import vn.uit.healthos.core.data.session.AppPreferencesRepository
import vn.uit.healthos.core.data.session.SessionCleaner
import vn.uit.healthos.core.data.session.SessionRepository
import vn.uit.healthos.core.data.session.SessionTokens
import vn.uit.healthos.core.data.session.TokenStore
import vn.uit.healthos.core.network.ApiResult
import vn.uit.healthos.core.network.AuthTokenDto
import vn.uit.healthos.core.network.apiCall
import vn.uit.healthos.core.network.map
import javax.inject.Inject
import javax.inject.Singleton

sealed interface LoginOutcome {
    data class SignedIn(val token: AuthTokenDto) : LoginOutcome
    data class MfaRequired(val challengeId: String, val expiresInSeconds: Int) : LoginOutcome
}

interface AuthRepository {
    suspend fun login(identifier: String, password: String): ApiResult<LoginOutcome>
    /** Signs in with a Google account, which creates the HealthOS account on first use. */
    suspend fun loginWithGoogle(identity: GoogleIdentity): ApiResult<LoginOutcome>
    suspend fun verifyMfa(challengeId: String, code: String): ApiResult<AuthTokenDto>
    suspend fun requestSignupOtp(
        email: String,
        name: String,
        username: String,
        password: String,
    ): ApiResult<OtpRequestedDto>

    suspend fun verifySignupOtp(email: String, code: String): ApiResult<AuthTokenDto>
    suspend fun requestResetOtp(email: String): ApiResult<OtpRequestedDto>
    suspend fun verifyResetOtp(email: String, code: String): ApiResult<OtpVerifiedDto>
    suspend fun resetPassword(email: String, newPassword: String, resetToken: String): ApiResult<LoginOutcome>
    /** Cancels a pending deletion; the caller signs in again afterwards to get a session. */
    suspend fun restoreAccount(ticket: String): ApiResult<Unit>
    suspend fun checkEmailAvailable(email: String): ApiResult<Boolean>
    suspend fun checkUsernameAvailable(username: String): ApiResult<Boolean>
    suspend fun logout()
}

@Singleton
class NetworkAuthRepository internal constructor(
    private val api: AuthApi,
    private val json: Json,
    private val currentRefreshToken: () -> String?,
    private val onSignedInCleanup: suspend (String) -> Unit,
    private val onSignedOutCleanup: suspend () -> Unit,
    private val saveOnboardingStatus: suspend (String) -> Unit,
    private val saveSession: suspend (SessionTokens) -> Unit,
    private val clearSession: suspend () -> Unit,
) : AuthRepository {

    @Inject
    constructor(
        api: AuthApi,
        json: Json,
        sessionRepository: SessionRepository,
        tokenStore: TokenStore,
        preferencesRepository: AppPreferencesRepository,
        sessionCleaner: SessionCleaner,
    ) : this(
        api = api,
        json = json,
        currentRefreshToken = { tokenStore.current()?.refreshToken },
        onSignedInCleanup = sessionCleaner::onSignedIn,
        onSignedOutCleanup = sessionCleaner::onSignedOut,
        saveOnboardingStatus = preferencesRepository::setOnboardingStatus,
        saveSession = sessionRepository::signIn,
        clearSession = sessionRepository::signOut,
    )

    override suspend fun login(identifier: String, password: String): ApiResult<LoginOutcome> {
        val result = apiCall(json) {
            val raw = api.login(LoginBody(identifier = identifier.trim(), password = password)).data
            parseLoginOutcome(raw)
        }
        if (result is ApiResult.Success && result.data is LoginOutcome.SignedIn) {
            persistAuthToken(result.data.token)
        }
        return result
    }

    override suspend fun loginWithGoogle(identity: GoogleIdentity): ApiResult<LoginOutcome> {
        val result = apiCall(json) {
            parseLoginOutcome(api.loginWithGoogle(GoogleSignInBody(identity.idToken, identity.nonce)).data)
        }
        if (result is ApiResult.Success && result.data is LoginOutcome.SignedIn) {
            persistAuthToken(result.data.token)
        }
        return result
    }

    override suspend fun verifyMfa(challengeId: String, code: String): ApiResult<AuthTokenDto> {
        val result = apiCall(json) {
            api.loginMfa(MfaLoginVerifyBody(challengeId = challengeId, code = code.trim())).data
        }
        if (result is ApiResult.Success) {
            persistAuthToken(result.data)
        }
        return result
    }

    override suspend fun requestSignupOtp(
        email: String,
        name: String,
        username: String,
        password: String,
    ): ApiResult<OtpRequestedDto> = apiCall(json) {
        api.requestOtp(
            RequestOtpBody(
                email = email.trim().lowercase(),
                purpose = "signup",
                name = name.trim(),
                username = username.trim().lowercase(),
                password = password,
            ),
        ).data
    }

    override suspend fun verifySignupOtp(email: String, code: String): ApiResult<AuthTokenDto> {
        val result = apiCall(json) {
            val raw = api.verifyOtp(
                VerifyOtpBody(
                    email = email.trim().lowercase(),
                    purpose = "signup",
                    code = code.trim(),
                ),
            ).data
            json.decodeFromJsonElement(AuthTokenDto.serializer(), raw)
        }
        if (result is ApiResult.Success) {
            persistAuthToken(result.data)
        }
        return result
    }

    override suspend fun requestResetOtp(email: String): ApiResult<OtpRequestedDto> = apiCall(json) {
        api.requestOtp(
            RequestOtpBody(
                email = email.trim().lowercase(),
                purpose = "reset_password",
            ),
        ).data
    }

    override suspend fun verifyResetOtp(email: String, code: String): ApiResult<OtpVerifiedDto> = apiCall(json) {
        val raw = api.verifyOtp(
            VerifyOtpBody(
                email = email.trim().lowercase(),
                purpose = "reset_password",
                code = code.trim(),
            ),
        ).data
        json.decodeFromJsonElement(OtpVerifiedDto.serializer(), raw)
    }

    override suspend fun resetPassword(
        email: String,
        newPassword: String,
        resetToken: String,
    ): ApiResult<LoginOutcome> {
        val result = apiCall(json) {
            val raw = api.resetPassword(
                ResetPasswordBody(
                    email = email.trim().lowercase(),
                    newPassword = newPassword,
                    resetToken = resetToken,
                ),
            ).data
            parseLoginOutcome(raw)
        }
        if (result is ApiResult.Success && result.data is LoginOutcome.SignedIn) {
            persistAuthToken(result.data.token)
        }
        return result
    }

    override suspend fun restoreAccount(ticket: String): ApiResult<Unit> =
        apiCall(json) { api.restoreAccount("Bearer $ticket") }.map { }

    private fun parseLoginOutcome(raw: JsonElement): LoginOutcome {
        val obj = raw.jsonObject
        val isMfa = obj["mfa_required"]?.jsonPrimitive?.booleanOrNull == true
        return if (isMfa) {
            val mfa = json.decodeFromJsonElement(MfaLoginRequiredDto.serializer(), raw)
            LoginOutcome.MfaRequired(mfa.challengeId, mfa.expiresInSeconds)
        } else {
            val token = json.decodeFromJsonElement(AuthTokenDto.serializer(), raw)
            LoginOutcome.SignedIn(token)
        }
    }

    override suspend fun checkEmailAvailable(email: String): ApiResult<Boolean> = apiCall(json) {
        api.checkEmail(email.trim().lowercase()).available
    }

    override suspend fun checkUsernameAvailable(username: String): ApiResult<Boolean> = apiCall(json) {
        api.checkUsername(username.trim().lowercase()).available
    }

    override suspend fun logout() {
        val refresh = currentRefreshToken()
        runCatching { api.logout(LogoutBody(refreshToken = refresh)) }
        clearSession()
        onSignedOutCleanup()
    }

    private suspend fun persistAuthToken(token: AuthTokenDto) {
        onSignedInCleanup(token.userId)
        saveOnboardingStatus(token.onboardingStatus)
        saveSession(
            SessionTokens(
                accessToken = token.accessToken,
                refreshToken = token.refreshToken,
                userId = token.userId,
            ),
        )
    }
}
