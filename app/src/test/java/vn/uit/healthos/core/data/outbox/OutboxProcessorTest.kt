package vn.uit.healthos.core.data.outbox

import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.uit.healthos.core.network.ApiError
import vn.uit.healthos.core.network.ApiResult
import vn.uit.healthos.feature.safety.OUTBOX_TYPE_SOS_EMAIL

class OutboxProcessorTest {

    private class FakeStore(items: List<OutboxEntity>) : OutboxStore {
        val items = items.toMutableList()
        override suspend fun pending(afterId: Long, limit: Int) =
            items.filter { it.id > afterId }.sortedBy { it.id }.take(limit)
        override suspend fun delete(id: Long) { items.removeAll { it.id == id } }
        override suspend fun markFailed(id: Long, error: String) {
            val i = items.indexOfFirst { it.id == id }
            items[i] = items[i].copy(attempts = items[i].attempts + 1, lastError = error)
        }
        override suspend fun markHeld(id: Long, error: String) {
            val i = items.indexOfFirst { it.id == id }
            items[i] = items[i].copy(lastError = error)
        }
    }

    private fun item(id: Long, type: String = "meal.create", attempts: Int = 0, owner: String? = null) =
        OutboxEntity(
            id = id,
            type = type,
            payloadJson = """{"id":$id}""",
            createdAt = id,
            attempts = attempts,
            ownerUserId = owner,
        )

    /** The signed-in account the processor sees; tests switch it to simulate sign-out and account changes. */
    private var session: String? = "user-a"

    private var currentTimeMs: Long = 1_000L

    private fun processor(
        store: OutboxStore,
        handlers: Map<String, OutboxHandler>,
        maxAttempts: Int = 20,
        batchSize: Int = 50,
    ) = OutboxProcessor(
        store = store,
        handlers = handlers,
        sessionUserId = { session },
        maxAttempts = maxAttempts,
        batchSize = batchSize,
        nowMs = { currentTimeMs },
    )

    private val unauthorized = ApiResult.Failure(ApiError("HTTP_401", "expired", httpStatus = 401))
    private val forbidden = ApiResult.Failure(ApiError("FORBIDDEN", "no", httpStatus = 403))

    private val networkDown = ApiResult.Failure(ApiError(ApiError.NETWORK, "offline"))

    @Test
    fun `network failure keeps the item and asks for retry, next run sends it`() = runTest {
        val store = FakeStore(listOf(item(1)))
        var online = false
        val processor = processor(store, mapOf("meal.create" to OutboxHandler {
            if (online) ApiResult.Success(Unit) else networkDown
        }))

        assertEquals(OutboxRunResult.RETRY, processor.run())
        assertEquals(0, store.items.single().attempts)
        assertEquals("NETWORK_ERROR: offline", store.items.single().lastError)

        online = true
        assertEquals(OutboxRunResult.SUCCESS, processor.run())
        assertTrue(store.items.isEmpty())
    }

    @Test
    fun `items are sent oldest first`() = runTest {
        val store = FakeStore(listOf(item(3), item(1), item(2)))
        val sent = mutableListOf<String>()
        val processor = processor(store, mapOf("meal.create" to OutboxHandler {
            sent += it
            ApiResult.Success(Unit)
        }), batchSize = 2)

        processor.run()

        assertEquals(listOf("""{"id":1}""", """{"id":2}""", """{"id":3}"""), sent)
    }

    @Test
    fun `client errors, unknown types and exhausted items are dropped`() = runTest {
        val store = FakeStore(listOf(item(1), item(2, type = "unknown"), item(3, attempts = 19)))
        val processor = processor(store, mapOf("meal.create" to OutboxHandler { payload ->
            if (payload.contains("1")) {
                ApiResult.Failure(ApiError("VALIDATION_ERROR", "bad", httpStatus = 422))
            } else {
                ApiResult.Failure(ApiError("HTTP_500", "boom", httpStatus = 500))
            }
        }), maxAttempts = 20)

        assertEquals(OutboxRunResult.SUCCESS, processor.run())
        assertTrue(store.items.isEmpty())
    }

    @Test
    fun `handler exception is retried, not lost`() = runTest {
        val store = FakeStore(listOf(item(1)))
        val processor = processor(store, mapOf("meal.create" to OutboxHandler { error("boom") }))

        assertEquals(OutboxRunResult.RETRY, processor.run())
        assertEquals(1, store.items.size)
    }

    @Test
    fun `without a session nothing is sent and nothing is dropped or counted`() = runTest {
        val store = FakeStore(listOf(item(1), item(2, type = "unknown")))
        var calls = 0
        session = null
        val processor = processor(store, mapOf("meal.create" to OutboxHandler {
            calls++
            ApiResult.Success(Unit)
        }))

        assertEquals(OutboxRunResult.HELD, processor.run())
        assertEquals(0, calls)
        assertEquals(listOf(0, 0), store.items.map { it.attempts })

        session = "user-a"
        assertEquals(OutboxRunResult.SUCCESS, processor.run())
        assertEquals(1, calls)
        assertTrue(store.items.isEmpty())
    }

    @Test
    fun `401 keeps the item without burning an attempt and stops the run`() = runTest {
        val store = FakeStore(listOf(item(1, attempts = 19), item(2)))
        val sent = mutableListOf<String>()
        val processor = processor(store, mapOf("meal.create" to OutboxHandler {
            sent += it
            // The authenticator gives up and clears the session together with the 401.
            session = null
            unauthorized
        }), maxAttempts = 20)

        assertEquals(OutboxRunResult.HELD, processor.run())
        assertEquals(listOf("""{"id":1}"""), sent)
        assertEquals(2, store.items.size)
        assertEquals(19, store.items.first().attempts)
        assertEquals("HTTP_401: expired", store.items.first().lastError)
    }

    @Test
    fun `401 while a session is still stored asks for a retry`() = runTest {
        val store = FakeStore(listOf(item(1)))
        val processor = processor(store, mapOf("meal.create" to OutboxHandler { unauthorized }))

        assertEquals(OutboxRunResult.RETRY, processor.run())
        assertEquals(0, store.items.single().attempts)
    }

    @Test
    fun `403 holds that item and the rest of the queue still goes out`() = runTest {
        val store = FakeStore(listOf(item(1), item(2)))
        val processor = processor(store, mapOf("meal.create" to OutboxHandler { payload ->
            if (payload.contains("1")) forbidden else ApiResult.Success(Unit)
        }))

        assertEquals(OutboxRunResult.HELD, processor.run())
        assertEquals(listOf(1L), store.items.map { it.id })
        assertEquals(0, store.items.single().attempts)
    }

    @Test
    fun `items queued by another account wait for that account`() = runTest {
        val store = FakeStore(listOf(item(1, type = "sos.email", owner = "user-a"), item(2, owner = null)))
        val sent = mutableListOf<String>()
        val handler = OutboxHandler {
            sent += it
            ApiResult.Success(Unit)
        }
        val processor = processor(store, mapOf("meal.create" to handler, "sos.email" to handler))

        session = "user-b"
        assertEquals(OutboxRunResult.HELD, processor.run())
        assertEquals(listOf("""{"id":2}"""), sent)
        assertEquals(listOf(1L), store.items.map { it.id })

        session = "user-a"
        assertEquals(OutboxRunResult.SUCCESS, processor.run())
        assertTrue(store.items.isEmpty())
    }

    @Test
    fun `SOS emails are kept when the account data is wiped`() {
        assertTrue(OUTBOX_TYPE_SOS_EMAIL in OutboxRetention.SESSION_INDEPENDENT_TYPES)
        assertFalse("dm.send" in OutboxRetention.SESSION_INDEPENDENT_TYPES)
    }

    @Test
    fun `expired sos email item is dropped without sending and notifies onDropped`() = runTest {
        val createdAt = 10_000L
        currentTimeMs = createdAt + OutboxRetention.SOS_EMAIL_TTL_MS
        val store = FakeStore(listOf(OutboxEntity(id = 1, type = OUTBOX_TYPE_SOS_EMAIL, payloadJson = "{}", createdAt = createdAt, ownerUserId = "user-a")))
        var sent = false
        var droppedPayload: String? = null
        val handler = object : OutboxHandler {
            override suspend fun send(payloadJson: String): ApiResult<Unit> {
                sent = true
                return ApiResult.Success(Unit)
            }
            override suspend fun onDropped(payloadJson: String) {
                droppedPayload = payloadJson
            }
        }
        val processor = processor(store, mapOf(OUTBOX_TYPE_SOS_EMAIL to handler))

        assertEquals(OutboxRunResult.SUCCESS, processor.run())
        assertFalse(sent)
        assertEquals("{}", droppedPayload)
        assertTrue(store.items.isEmpty())
    }

    @Test
    fun `sos email item within 24 hours is sent normally`() = runTest {
        val createdAt = 10_000L
        currentTimeMs = createdAt + OutboxRetention.SOS_EMAIL_TTL_MS - 1L
        val store = FakeStore(listOf(OutboxEntity(id = 1, type = OUTBOX_TYPE_SOS_EMAIL, payloadJson = "{}", createdAt = createdAt, ownerUserId = "user-a")))
        var sent = false
        val processor = processor(store, mapOf(OUTBOX_TYPE_SOS_EMAIL to OutboxHandler {
            sent = true
            ApiResult.Success(Unit)
        }))

        assertEquals(OutboxRunResult.SUCCESS, processor.run())
        assertTrue(sent)
        assertTrue(store.items.isEmpty())
    }

    @Test
    fun `expired sos email item is dropped even while signed out or held by another account`() = runTest {
        val createdAt = 10_000L
        currentTimeMs = createdAt + OutboxRetention.SOS_EMAIL_TTL_MS + 1_000L
        val store = FakeStore(
            listOf(
                OutboxEntity(id = 1, type = OUTBOX_TYPE_SOS_EMAIL, payloadJson = "{\"id\":1}", createdAt = createdAt, ownerUserId = "user-a"),
                OutboxEntity(id = 2, type = OUTBOX_TYPE_SOS_EMAIL, payloadJson = "{\"id\":2}", createdAt = createdAt, ownerUserId = "user-c"),
            ),
        )
        var sends = 0
        session = null
        val processor = processor(store, mapOf(OUTBOX_TYPE_SOS_EMAIL to OutboxHandler {
            sends++
            ApiResult.Success(Unit)
        }))

        assertEquals(OutboxRunResult.SUCCESS, processor.run())
        assertEquals(0, sends)
        assertTrue(store.items.isEmpty())
    }

    @Test
    fun `non-SOS items older than 24 hours are still sent`() = runTest {
        val createdAt = 10_000L
        currentTimeMs = createdAt + OutboxRetention.SOS_EMAIL_TTL_MS * 7
        val store = FakeStore(listOf(OutboxEntity(id = 1, type = "meal.create", payloadJson = "{}", createdAt = createdAt)))
        var sent = false
        val processor = processor(store, mapOf("meal.create" to OutboxHandler {
            sent = true
            ApiResult.Success(Unit)
        }))

        assertEquals(OutboxRunResult.SUCCESS, processor.run())
        assertTrue(sent)
        assertTrue(store.items.isEmpty())
    }

    @Test
    fun `long outage and rate limiting never exhaust the attempt limit`() = runTest {
        val store = FakeStore(listOf(item(1, attempts = 19), item(2, attempts = 19)))
        val rateLimited = ApiResult.Failure(ApiError("RATE_LIMITED", "slow down", httpStatus = 429))
        val processor = processor(store, mapOf("meal.create" to OutboxHandler { payload ->
            if (payload.contains("\"id\":1")) networkDown else rateLimited
        }))

        repeat(5) { assertEquals(OutboxRunResult.RETRY, processor.run()) }

        assertEquals(listOf(19, 19), store.items.map { it.attempts })
    }

    @Test
    fun `server errors still count attempts`() = runTest {
        val store = FakeStore(listOf(item(1)))
        val processor = processor(store, mapOf("meal.create" to OutboxHandler {
            ApiResult.Failure(ApiError("HTTP_500", "boom", httpStatus = 500))
        }))

        assertEquals(OutboxRunResult.RETRY, processor.run())
        assertEquals(1, store.items.single().attempts)
    }

    @Test
    fun `retry delay doubles from 30 seconds and is capped at 5 minutes`() {
        assertEquals(30_000L, OutboxBackoff.delayMs(1))
        assertEquals(60_000L, OutboxBackoff.delayMs(2))
        assertEquals(240_000L, OutboxBackoff.delayMs(4))
        assertEquals(300_000L, OutboxBackoff.delayMs(5))
        assertEquals(300_000L, OutboxBackoff.delayMs(37))
        assertEquals(300_000L, OutboxBackoff.delayMs(Int.MAX_VALUE))
    }

    @Test
    fun `a run cancelled mid-send records that item and stops before the next`() = runTest {
        val store = FakeStore(listOf(item(1), item(2)))
        val sent = mutableListOf<String>()
        lateinit var run: Job
        val handler = OutboxHandler { payload ->
            sent += payload
            run.cancel()
            ApiResult.Success(Unit)
        }
        run = launch { processor(store, mapOf("meal.create" to handler)).run() }
        run.join()

        assertEquals(listOf("""{"id":1}"""), sent)
        assertEquals(listOf(2L), store.items.map { it.id })
    }
}
