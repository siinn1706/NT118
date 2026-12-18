package vn.uit.healthos.core.network

import okhttp3.Interceptor
import okhttp3.Response
import vn.uit.healthos.core.data.session.TokenStore

/** Identifies which signed-in account owned the bearer token attached to an OkHttp request. */
data class SessionUserTag(val userId: String)

/** Adds the current bearer token unless the request already carries an Authorization header. */
class AuthInterceptor(private val tokenStore: TokenStore) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (request.header(AUTHORIZATION) != null) return chain.proceed(request)
        val tokens = tokenStore.current() ?: return chain.proceed(request)
        return chain.proceed(
            request.newBuilder()
                .header(AUTHORIZATION, "Bearer ${tokens.accessToken}")
                .tag(SessionUserTag::class.java, SessionUserTag(tokens.userId))
                .build(),
        )
    }

    companion object {
        const val AUTHORIZATION = "Authorization"
    }
}
