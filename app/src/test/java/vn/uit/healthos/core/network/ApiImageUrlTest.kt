package vn.uit.healthos.core.network

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import vn.uit.healthos.core.data.session.SessionTokens
import vn.uit.healthos.core.data.session.TokenStore
import java.io.IOException
import java.util.concurrent.TimeUnit

class ApiImageUrlTest {

    private lateinit var apiServer: MockWebServer
    private lateinit var foreignServer: MockWebServer

    @Before
    fun setUp() {
        apiServer = MockWebServer()
        foreignServer = MockWebServer()
        apiServer.start()
        foreignServer.start()
    }

    @After
    fun tearDown() {
        apiServer.shutdown()
        foreignServer.shutdown()
    }

    @Test
    fun resolveApiImageUrlJoinsRelativePathsWithoutDoubleSlash() {
        val baseUrl = "http://10.0.2.2:8000/"
        val rel = "/v1/conversations/conv-1/attachments/chat-images/u1/conv-1/img.png"
        assertEquals(
            "http://10.0.2.2:8000/v1/conversations/conv-1/attachments/chat-images/u1/conv-1/img.png",
            resolveApiImageUrl(rel, baseUrl),
        )
        assertFalse(resolveApiImageUrl(rel, baseUrl).contains("//v1/"))

        assertEquals("https://cdn.example.com/a.png", resolveApiImageUrl("https://cdn.example.com/a.png", baseUrl))
        assertEquals("content://media/external/1", resolveApiImageUrl("content://media/external/1", baseUrl))
        assertEquals("file:///tmp/preview.jpg", resolveApiImageUrl("file:///tmp/preview.jpg", baseUrl))
    }

    @Test
    fun isChatAttachmentUrlMatchesOnlyConfiguredOriginAndAttachmentPath() {
        val baseUrl = "http://10.0.2.2:8000/"
        assertTrue(isChatAttachmentUrl("http://10.0.2.2:8000/v1/conversations/1/attachments/a.png", baseUrl))
        assertFalse(isChatAttachmentUrl("https://evil.example.com/v1/conversations/1/attachments/a.png", baseUrl))
        assertFalse(isChatAttachmentUrl("http://10.0.2.2:9000/v1/conversations/1/attachments/a.png", baseUrl))
        assertFalse(isChatAttachmentUrl("content://media/external/1", baseUrl))
        assertFalse(isChatAttachmentUrl("http://10.0.2.2:8000/v1/users/me", baseUrl))
        assertFalse(isChatAttachmentUrl("http://10.0.2.2:8000/v1/conversations/1/attachments/", baseUrl))
        assertFalse(isChatAttachmentUrl("http://10.0.2.2:8000/v1/conversations/1/messages", baseUrl))
        // Chat bubbles must never send bearer tokens to meal or avatar routes, even via traversal.
        assertFalse(isChatAttachmentUrl("http://10.0.2.2:8000/v1/meals/meal-1/image", baseUrl))
        assertFalse(isChatAttachmentUrl("http://10.0.2.2:8000/v1/users/user-1/avatar", baseUrl))
        assertFalse(isChatAttachmentUrl("http://10.0.2.2:8000/v1/users/user-1/avatar?v=abc123", baseUrl))
        assertFalse(
            isChatAttachmentUrl("http://10.0.2.2:8000/v1/conversations/1/attachments/../../../meals/m1/image", baseUrl),
        )
    }

    @Test
    fun isTrustedApiImageUrlMatchesMealImagesAndUserAvatarsOnly() {
        val baseUrl = "https://api.healthos.example.com/"
        assertTrue(isTrustedApiImageUrl("https://api.healthos.example.com/v1/meals/meal-42/image", baseUrl))
        assertTrue(isTrustedApiImageUrl("https://api.healthos.example.com/v1/meals/meal-42/image?v=1", baseUrl))
        assertTrue(isTrustedApiImageUrl("https://api.healthos.example.com/v1/users/u-99/avatar", baseUrl))
        assertTrue(isTrustedApiImageUrl("https://api.healthos.example.com/v1/users/u-99/avatar?v=deadbeef", baseUrl))

        assertFalse(isTrustedApiImageUrl("https://evil.example.com/v1/meals/meal-42/image", baseUrl))
        assertFalse(isTrustedApiImageUrl("http://api.healthos.example.com/v1/users/u-99/avatar", baseUrl))
        assertFalse(isTrustedApiImageUrl("https://api.healthos.example.com/v1/conversations/1/attachments/a.png", baseUrl))
        assertFalse(isTrustedApiImageUrl("https://api.healthos.example.com/v1/users/me", baseUrl))
        assertFalse(isTrustedApiImageUrl("https://api.healthos.example.com/v1/meals/meal-42/image/extra", baseUrl))
        assertFalse(isTrustedApiImageUrl("https://api.healthos.example.com/v1/users/u-99/avatar/extra", baseUrl))
        assertFalse(isTrustedApiImageUrl("https://api.healthos.example.com/v1/meals/../../users/me", baseUrl))
    }

    @Test
    fun hostOnlyInterceptorSendsTokenToApiHostAndRefusesForeignHost() {
        val baseUrl = apiServer.url("/").toString()
        val store = object : TokenStore {
            private val flow = MutableStateFlow<SessionTokens?>(SessionTokens("secret-jwt", "r1", "u1"))
            override val tokens: Flow<SessionTokens?> = flow
            override fun current(): SessionTokens? = flow.value
            override suspend fun save(tokens: SessionTokens) { flow.value = tokens }
            override suspend fun clear() { flow.value = null }
            override suspend fun replaceIfCurrent(expectedRefreshToken: String, next: SessionTokens) = true
            override suspend fun clearIfCurrent(expectedRefreshToken: String?) = true
        }

        val client = OkHttpClient.Builder()
            .followRedirects(false)
            .addInterceptor(ApiHostOnlyInterceptor(baseUrl))
            .addInterceptor(AuthInterceptor(store))
            .build()

        apiServer.enqueue(MockResponse().setResponseCode(200).setBody("ok"))
        val okReq = Request.Builder()
            .url(resolveApiImageUrl("/v1/conversations/1/attachments/chat-images/a.png", baseUrl))
            .build()
        client.newCall(okReq).execute().use { res ->
            assertEquals(200, res.code)
        }
        assertEquals("Bearer secret-jwt", apiServer.takeRequest().getHeader("Authorization"))

        foreignServer.enqueue(MockResponse().setResponseCode(200).setBody("should-not-hit"))
        val foreignReq = Request.Builder()
            .url(foreignServer.url("/v1/conversations/1/attachments/chat-images/a.png"))
            .build()
        var threw = false
        try {
            client.newCall(foreignReq).execute().close()
        } catch (_: IOException) {
            threw = true
        }
        assertTrue(threw)
        assertNull(foreignServer.takeRequest(100, TimeUnit.MILLISECONDS))
    }
}
