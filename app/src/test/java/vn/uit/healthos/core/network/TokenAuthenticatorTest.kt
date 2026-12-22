package vn.uit.healthos.core.network

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import vn.uit.healthos.core.data.session.SessionEvents
import vn.uit.healthos.core.data.session.SessionTokens
import vn.uit.healthos.core.data.session.TokenStore
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class TokenAuthenticatorTest {

    private class InMemoryTokenStore(initial: SessionTokens?) : TokenStore {
        private val mutex = Mutex()
        private val state = MutableStateFlow(initial)
        override val tokens: Flow<SessionTokens?> = state
        override fun current(): SessionTokens? = state.value
        override suspend fun save(tokens: SessionTokens) {
            mutex.withLock { state.value = tokens }
        }
        override suspend fun clear() {
            mutex.withLock { state.value = null }
        }

        override suspend fun replaceIfCurrent(expectedRefreshToken: String, next: SessionTokens): Boolean =
            mutex.withLock {
                val cur = state.value ?: return false
                if (cur.refreshToken != expectedRefreshToken) return false
                state.value = next
                true
            }

        override suspend fun clearIfCurrent(expectedRefreshToken: String?): Boolean =
            mutex.withLock {
                val cur = state.value ?: return false
                if (cur.refreshToken != expectedRefreshToken) return false
                state.value = null
                true
            }
    }

    private val json = Json { ignoreUnknownKeys = true }
    private val server = MockWebServer()
    private val refreshCalls = AtomicInteger()
    private var refreshStatus = 200
    private lateinit var store: InMemoryTokenStore
    private lateinit var events: SessionEvents
    private lateinit var client: OkHttpClient
    private lateinit var authenticator: TokenAuthenticator

    @Before
    fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/v1/auth/refresh" -> {
                    refreshCalls.incrementAndGet()
                    Thread.sleep(200)
                    if (refreshStatus == 200) {
                        MockResponse().setResponseCode(200).setBody(
                            """{"data":{"access_token":"new","refresh_token":"r2","user_id":"u1"}}""",
                        )
                    } else {
                        MockResponse().setResponseCode(refreshStatus)
                            .setBody("""{"error":{"code":"AUTH_INVALID_REFRESH","message":"bad"}}""")
                    }
                }
                else -> if (request.getHeader("Authorization") == "Bearer new") {
                    MockResponse().setResponseCode(200).setBody("""{"ok":true}""")
                } else {
                    MockResponse().setResponseCode(401)
                }
            }
        }
        server.start()

        store = InMemoryTokenStore(SessionTokens("old", "r1", "u1"))
        events = SessionEvents()
        val refreshApi = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .client(OkHttpClient())
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(TokenRefreshApi::class.java)
        authenticator = TokenAuthenticator(store, refreshApi, events, replacementWaitMillis = 2_000)
        client = OkHttpClient.Builder()
            .addInterceptor(AuthInterceptor(store))
            .authenticator(authenticator)
            .build()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `parallel 401s trigger a single refresh and both requests succeed`() {
        val pool = Executors.newFixedThreadPool(2)
        val start = CountDownLatch(1)
        val codes = (1..2).map {
            pool.submit<Int> {
                start.await()
                client.newCall(Request.Builder().url(server.url("/v1/data")).build()).execute().use { it.code }
            }
        }
        start.countDown()
        val results = codes.map { it.get(10, TimeUnit.SECONDS) }
        pool.shutdown()

        assertEquals(listOf(200, 200), results)
        assertEquals(1, refreshCalls.get())
        assertEquals(SessionTokens("new", "r2", "u1"), store.current())
    }

    @Test
    fun `rejected refresh token clears the session`() {
        refreshStatus = 401
        val code = client.newCall(Request.Builder().url(server.url("/v1/data")).build()).execute().use { it.code }

        assertEquals(401, code)
        assertNull(store.current())
    }

    @Test
    fun `401 while the session is being replaced waits for the new tokens`() {
        refreshStatus = 401
        val pool = Executors.newSingleThreadExecutor()
        val code = kotlinx.coroutines.runBlocking {
            val request = authenticator.replacingSession {
                val pending = pool.submit<Int> {
                    client.newCall(Request.Builder().url(server.url("/v1/data")).build()).execute().use { it.code }
                }
                kotlinx.coroutines.delay(500)
                store.save(SessionTokens("new", "r2", "u1"))
                pending
            }
            request.get(10, TimeUnit.SECONDS)
        }
        pool.shutdown()

        assertEquals(200, code)
        assertEquals(0, refreshCalls.get())
        assertEquals("new", store.current()?.accessToken)
    }

    @Test
    fun `a replacement that takes too long fails the request but keeps the session`() {
        refreshStatus = 401
        val code = kotlinx.coroutines.runBlocking {
            authenticator.replacingSession {
                client.newCall(Request.Builder().url(server.url("/v1/data")).build()).execute().use { it.code }
            }
        }

        assertEquals(401, code)
        assertEquals(0, refreshCalls.get())
        assertEquals("old", store.current()?.accessToken)
    }

    @Test
    fun `the replacing call itself can refresh an expired access token`() {
        val request = Request.Builder().url(server.url("/v1/data"))
            .tag(SessionReplacement::class.java, SessionReplacement)
            .build()
        val code = kotlinx.coroutines.runBlocking {
            authenticator.replacingSession { client.newCall(request).execute().use { it.code } }
        }

        assertEquals(200, code)
        assertEquals(1, refreshCalls.get())
    }

    @Test
    fun `server error during refresh keeps the session`() {
        refreshStatus = 503
        val code = client.newCall(Request.Builder().url(server.url("/v1/data")).build()).execute().use { it.code }

        assertEquals(401, code)
        assertEquals("old", store.current()?.accessToken)
    }

    @Test
    fun `clear during refresh discards refreshed tokens`() {
        val pool = Executors.newSingleThreadExecutor()
        val future = pool.submit<Int> {
            client.newCall(Request.Builder().url(server.url("/v1/data")).build()).execute().use { it.code }
        }
        Thread.sleep(50)
        kotlinx.coroutines.runBlocking { store.clear() }
        val code = future.get(10, TimeUnit.SECONDS)
        pool.shutdown()

        assertEquals(401, code)
        assertNull(store.current())
    }

    @Test
    fun `new session signed in during refresh keeps its tokens on both 200 and 401`() {
        val newer = SessionTokens("acc-b", "ref-b", "u2")

        // 200 branch
        val pool1 = Executors.newSingleThreadExecutor()
        val f1 = pool1.submit<Int> {
            client.newCall(Request.Builder().url(server.url("/v1/data")).build()).execute().use { it.code }
        }
        Thread.sleep(50)
        kotlinx.coroutines.runBlocking { store.save(newer) }
        val code1 = f1.get(10, TimeUnit.SECONDS)
        pool1.shutdown()
        assertEquals(401, code1)
        assertEquals(newer, store.current())

        // 401 branch
        store = InMemoryTokenStore(SessionTokens("old", "r1", "u1"))
        refreshStatus = 401
        val refreshApi = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .client(OkHttpClient())
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(TokenRefreshApi::class.java)
        val c2 = OkHttpClient.Builder()
            .addInterceptor(AuthInterceptor(store))
            .authenticator(TokenAuthenticator(store, refreshApi, events))
            .build()
        val pool2 = Executors.newSingleThreadExecutor()
        val f2 = pool2.submit<Int> {
            c2.newCall(Request.Builder().url(server.url("/v1/data")).build()).execute().use { it.code }
        }
        Thread.sleep(50)
        kotlinx.coroutines.runBlocking { store.save(newer) }
        val code2 = f2.get(10, TimeUnit.SECONDS)
        pool2.shutdown()
        assertEquals(401, code2)
        assertEquals(newer, store.current())
    }

    @Test
    fun `does not replay Account A request with Account B token`() {
        // Account A sends a request with "acc-a" tagged u1; while it is in flight, Account B ("u2") signs in.
        val accountB = SessionTokens("acc-b", "ref-b", "u2")
        val seenAuthHeaders = java.util.Collections.synchronizedList(mutableListOf<String?>())
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                seenAuthHeaders.add(request.getHeader("Authorization"))
                // Simulate account switch happening right as Account A's request hits 401.
                kotlinx.coroutines.runBlocking { store.save(accountB) }
                return MockResponse().setResponseCode(401)
            }
        }
        store = InMemoryTokenStore(SessionTokens("acc-a", "ref-a", "u1"))
        val refreshApi = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .client(OkHttpClient())
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(TokenRefreshApi::class.java)
        val authClient = OkHttpClient.Builder()
            .addInterceptor(AuthInterceptor(store))
            .authenticator(TokenAuthenticator(store, refreshApi, events))
            .build()

        val code = authClient.newCall(Request.Builder().url(server.url("/v1/data")).build()).execute().use { it.code }

        assertEquals(401, code)
        assertEquals(listOf("Bearer acc-a"), seenAuthHeaders)
        assertEquals(0, refreshCalls.get())
        assertEquals(accountB, store.current())
    }

    @Test
    fun `redirect before 401 still refreshes once and succeeds`() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/v1/redirect-me" -> MockResponse()
                    .setResponseCode(307)
                    .addHeader("Location", "/v1/data")
                "/v1/auth/refresh" -> {
                    refreshCalls.incrementAndGet()
                    MockResponse().setResponseCode(200).setBody(
                        """{"data":{"access_token":"new","refresh_token":"r2","user_id":"u1"}}""",
                    )
                }
                else -> if (request.getHeader("Authorization") == "Bearer new") {
                    MockResponse().setResponseCode(200).setBody("""{"ok":true}""")
                } else {
                    MockResponse().setResponseCode(401)
                }
            }
        }

        val code = client.newCall(Request.Builder().url(server.url("/v1/redirect-me")).build()).execute().use { it.code }

        assertEquals(200, code)
        assertEquals(1, refreshCalls.get())
        assertEquals(SessionTokens("new", "r2", "u1"), store.current())
    }

    @Test
    fun `second 401 after refresh stops retrying`() {
        val dataCalls = AtomicInteger()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/v1/auth/refresh" -> {
                    refreshCalls.incrementAndGet()
                    MockResponse().setResponseCode(200).setBody(
                        """{"data":{"access_token":"still-bad","refresh_token":"r2","user_id":"u1"}}""",
                    )
                }
                else -> {
                    dataCalls.incrementAndGet()
                    MockResponse().setResponseCode(401)
                }
            }
        }

        val code = client.newCall(Request.Builder().url(server.url("/v1/data")).build()).execute().use { it.code }

        assertEquals(401, code)
        assertEquals(1, refreshCalls.get())
        assertEquals(2, dataCalls.get())
    }
}
