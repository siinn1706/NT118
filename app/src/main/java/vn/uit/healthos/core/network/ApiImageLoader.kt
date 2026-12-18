package vn.uit.healthos.core.network

import coil3.ImageLoader
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException

/** Resolves a relative `/v1/...` attachment path against [baseUrl] without producing `//v1/`. */
fun resolveApiImageUrl(url: String, baseUrl: String): String {
    if (!url.startsWith("/v1/")) return url
    val base = baseUrl.toHttpUrlOrNull() ?: return url
    return base.resolve(url)?.toString() ?: url
}

private val ATTACHMENT_PATH = Regex("^/v1/conversations/[^/]+/attachments/.+")
private val TRUSTED_API_IMAGE_PATH = Regex("^/v1/(meals/[^/]+/image|users/[^/]+/avatar)$")

/**
 * True when [url] targets the same origin as [baseUrl] and a chat attachment path. Only that path gets the
 * signed-in token inside chat bubbles: a chat partner chooses the URL, so any other API path (such as
 * `/v1/meals/{id}/image`) must never be fetched with the viewer's bearer token.
 */
fun isChatAttachmentUrl(url: String, baseUrl: String): Boolean {
    val parsed = url.toHttpUrlOrNull() ?: return false
    val allowed = baseUrl.toHttpUrlOrNull() ?: return false
    return parsed.isSameOrigin(allowed) && ATTACHMENT_PATH.matches(parsed.encodedPath)
}

/**
 * True when [url] targets the same origin as [baseUrl] and a first-party meal photo or user avatar proxy route.
 * [HttpUrl.encodedPath] ignores cache-busting query parameters such as `?v=...`.
 */
fun isTrustedApiImageUrl(url: String, baseUrl: String): Boolean {
    val parsed = url.toHttpUrlOrNull() ?: return false
    val allowed = baseUrl.toHttpUrlOrNull() ?: return false
    return parsed.isSameOrigin(allowed) && TRUSTED_API_IMAGE_PATH.matches(parsed.encodedPath)
}

private fun HttpUrl.isSameOrigin(other: HttpUrl): Boolean =
    scheme.equals(other.scheme, ignoreCase = true) &&
        host.equals(other.host, ignoreCase = true) &&
        port == other.port

/**
 * Blocks any request whose target host/scheme/port differs from [allowedOrigin], ensuring the
 * bearer token on the dedicated image client is never transmitted to third-party hosts.
 */
class ApiHostOnlyInterceptor(private val allowedOrigin: HttpUrl) : Interceptor {
    constructor(baseUrl: String) : this(baseUrl.toHttpUrl())

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (!request.url.isSameOrigin(allowedOrigin)) {
            throw IOException("Refused authenticated image request to foreign host: ${request.url.host}")
        }
        return chain.proceed(request)
    }
}

/** Holds the dedicated Coil [ImageLoader] for authenticated API chat attachments. */
class ApiImageLoader(val imageLoader: ImageLoader) {
    suspend fun clearCaches() {
        imageLoader.memoryCache?.clear()
        withContext(Dispatchers.IO) {
            imageLoader.diskCache?.clear()
        }
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface ApiImageLoaderEntryPoint {
    fun apiImageLoader(): ApiImageLoader
}
