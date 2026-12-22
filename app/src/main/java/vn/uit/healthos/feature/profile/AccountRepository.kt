package vn.uit.healthos.feature.profile

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import vn.uit.healthos.core.data.session.SessionRepository
import vn.uit.healthos.core.data.session.SessionTokens
import vn.uit.healthos.core.network.ApiResult
import vn.uit.healthos.core.network.SessionReplacement
import vn.uit.healthos.core.network.TokenAuthenticator
import vn.uit.healthos.core.network.apiCall
import vn.uit.healthos.core.network.map
import vn.uit.healthos.feature.auth.AuthApi
import vn.uit.healthos.feature.auth.AuthRepository
import vn.uit.healthos.feature.auth.ChangePasswordBody
import javax.inject.Inject
import javax.inject.Singleton

/** Password change and account deletion for the signed-in user. */
@Singleton
class AccountRepository @Inject constructor(
    private val authApi: AuthApi,
    private val profileApi: ProfileApi,
    private val json: Json,
    private val sessionRepository: SessionRepository,
    private val authRepository: AuthRepository,
    private val tokenAuthenticator: TokenAuthenticator,
) {
    /**
     * The server signs every session out and hands this device a new token pair. Leaving the screen does not cancel
     * the call: without the new pair this device would be signed out as well.
     */
    suspend fun changePassword(currentPassword: String, newPassword: String): ApiResult<Unit> =
        withContext(NonCancellable) {
            tokenAuthenticator.replacingSession {
                val res = apiCall(json) {
                    authApi.changePassword(ChangePasswordBody(currentPassword, newPassword), SessionReplacement).data
                }
                if (res is ApiResult.Success) {
                    val token = res.data
                    sessionRepository.signIn(SessionTokens(token.accessToken, token.refreshToken, token.userId))
                }
                res.map { }
            }
        }

    /** On success the server has already revoked this session, so the local one is cleared too. */
    suspend fun deleteAccount(confirmationEmail: String, password: String): ApiResult<Unit> {
        val res = apiCall(json) { profileApi.deleteAccount(DeleteAccountBody(confirmationEmail.trim(), password)) }
        if (res is ApiResult.Success) authRepository.logout()
        return res.map { }
    }
}
