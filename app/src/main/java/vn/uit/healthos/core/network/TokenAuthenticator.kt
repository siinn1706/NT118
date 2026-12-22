package vn.uit.healthos.core.network

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Authenticator
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route
import vn.uit.healthos.core.data.session.SessionEvents
import vn.uit.healthos.core.data.session.SessionTokens
import vn.uit.healthos.core.data.session.TokenStore

/** Request tag for the call made inside [TokenAuthenticator.replacingSession], which must not wait for itself. */
object SessionReplacement

/**
 * Refreshes the access token once on 401 and retries the request.
 * Concurrent 401s share a single refresh: whoever enters the lock second sees the token already
 * changed and simply retries with it.
 */
class TokenAuthenticator(
    private val tokenStore: TokenStore,
    private val refreshApi: TokenRefreshApi,
    private val sessionEvents: SessionEvents,
    private val replacementWaitMillis: Long = 10_000,
) : Authenticator {

    private val lock = Any()
    private val replacement = Mutex()

    /**
     * Runs [block], which has the server revoke this session and then stores the new one. Requests that get a 401
     * meanwhile wait for the new tokens; refreshing with the revoked one would sign the user out. The call in
     * [block] must carry the [SessionReplacement] tag.
     */
    suspend fun <T> replacingSession(block: suspend () -> T): T = replacement.withLock { block() }

    override fun authenticate(route: Route?, response: Response): Request? {
        if (authResponseCount(response) >= 2) return null
        val authHeader = response.request.header(AuthInterceptor.AUTHORIZATION) ?: return null
        if (!authHeader.startsWith("Bearer ")) return null
        val failedToken = authHeader.removePrefix("Bearer ")
        val requestTag = response.request.tag(SessionUserTag::class.java) ?: return null

        if (response.request.tag(SessionReplacement::class.java) != null) {
            return refreshAndRetry(response, requestTag, failedToken)
        }
        return runBlocking {
            // Bounded, because waiting requests can fill the connection slots the replacing call itself needs.
            // Giving up only fails this request; the session stays.
            val acquired = withTimeoutOrNull(replacementWaitMillis) { replacement.lock(); true } ?: false
            if (!acquired) return@runBlocking null
            try {
                refreshAndRetry(response, requestTag, failedToken)
            } finally {
                replacement.unlock()
            }
        }
    }

    private fun refreshAndRetry(response: Response, requestTag: SessionUserTag, failedToken: String): Request? {
        synchronized(lock) {
            val current = tokenStore.current() ?: return null
            // Never re-sign an in-flight request from Account A with Account B's token.
            if (requestTag.userId != current.userId) return null
            if (current.accessToken != failedToken) {
                return response.request.withBearer(current.accessToken, current.userId)
            }

            val refreshToken = current.refreshToken ?: return expire(null)
            // A network failure during refresh keeps the session; only an explicit rejection signs out.
            val refreshResponse = runCatching { refreshApi.refresh(RefreshTokenBody(refreshToken)).execute() }
                .getOrNull()
                ?: return null
            if (refreshResponse.code() == 401 || refreshResponse.code() == 403) return expire(refreshToken)
            val refreshed = refreshResponse.takeIf { it.isSuccessful }?.body()?.data ?: return null

            val next = SessionTokens(
                accessToken = refreshed.accessToken,
                refreshToken = refreshed.refreshToken ?: refreshToken,
                userId = refreshed.userId,
            )
            if (next.userId != requestTag.userId) return null
            val replaced = runBlocking { tokenStore.replaceIfCurrent(refreshToken, next) }
            if (!replaced) return null
            return response.request.withBearer(next.accessToken, next.userId)
        }
    }

    private fun expire(expectedRefreshToken: String?): Request? {
        if (runBlocking { tokenStore.clearIfCurrent(expectedRefreshToken) }) {
            sessionEvents.notifyExpired()
        }
        return null
    }

    private fun Request.withBearer(token: String, userId: String): Request =
        newBuilder()
            .header(AuthInterceptor.AUTHORIZATION, "Bearer $token")
            .tag(SessionUserTag::class.java, SessionUserTag(userId))
            .build()
}

/** Counts 401 responses in [response]'s priorResponse chain so redirects (307/308 -> 401) still allow one refresh. */
internal fun authResponseCount(response: Response): Int {
    var count = 0
    var current: Response? = response
    while (current != null) {
        if (current.code == 401) count++
        current = current.priorResponse
    }
    return count
}
