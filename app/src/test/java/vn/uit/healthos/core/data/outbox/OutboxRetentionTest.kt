package vn.uit.healthos.core.data.outbox

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.uit.healthos.core.network.ApiResult
import vn.uit.healthos.feature.safety.OUTBOX_TYPE_SOS_EMAIL

class OutboxRetentionTest {

    @Test
    fun `an item queued while signed in belongs to the session account`() {
        assertEquals("user-a", OutboxRetention.ownerOf(sessionUserId = "user-a", localDataOwner = "user-a"))
    }

    @Test
    fun `an item queued after the session expired belongs to the last account on the phone`() {
        assertEquals("user-a", OutboxRetention.ownerOf(sessionUserId = null, localDataOwner = "user-a"))
    }

    @Test
    fun `an item queued before any account signed in has no owner`() {
        assertNull(OutboxRetention.ownerOf(sessionUserId = null, localDataOwner = null))
    }

    @Test
    fun `another account signing in drops kept items it does not own`() {
        assertTrue(OutboxRetention.dropsUnownedKeptItems(previousOwner = "user-a", userId = "user-b"))
    }

    @Test
    fun `the first account on a fresh phone drops ownerless kept items`() {
        assertTrue(OutboxRetention.dropsUnownedKeptItems(previousOwner = null, userId = "user-b"))
    }

    @Test
    fun `the same account signing back in keeps its queued SOS`() {
        assertFalse(OutboxRetention.dropsUnownedKeptItems(previousOwner = "user-a", userId = "user-a"))
    }

    @Test
    fun `an SOS queued without a session is held, not sent, when another account signs in`() = runTest {
        val owner = OutboxRetention.ownerOf(sessionUserId = null, localDataOwner = "user-a")
        val item = OutboxEntity(
            id = 1,
            type = OUTBOX_TYPE_SOS_EMAIL,
            payloadJson = "{}",
            createdAt = 0,
            ownerUserId = owner,
        )
        var sent = false
        val store = object : OutboxStore {
            val items = mutableListOf(item)
            override suspend fun pending(afterId: Long, limit: Int) = items.filter { it.id > afterId }
            override suspend fun delete(id: Long) { items.removeAll { it.id == id } }
            override suspend fun markFailed(id: Long, error: String) = Unit
            override suspend fun markHeld(id: Long, error: String) = Unit
        }
        val processor = OutboxProcessor(
            store = store,
            handlers = mapOf(
                item.type to OutboxHandler {
                    sent = true
                    ApiResult.Success(Unit)
                },
            ),
            sessionUserId = { "user-b" },
            nowMs = { 1_000L },
        )

        assertEquals(OutboxRunResult.HELD, processor.run())
        assertFalse(sent)
    }

    @Test
    fun `SOS email expires at 24 hours while other types have no TTL`() {
        val ttl = OutboxRetention.SOS_EMAIL_TTL_MS
        assertEquals(24 * 60 * 60_000L, ttl)
        assertFalse(OutboxRetention.isExpired(OUTBOX_TYPE_SOS_EMAIL, createdAtMs = 1_000L, nowMs = 1_000L + ttl - 1L))
        assertTrue(OutboxRetention.isExpired(OUTBOX_TYPE_SOS_EMAIL, createdAtMs = 1_000L, nowMs = 1_000L + ttl))
        assertTrue(OutboxRetention.isExpired(OUTBOX_TYPE_SOS_EMAIL, createdAtMs = 1_000L, nowMs = 1_000L + ttl + 60_000L))
        assertFalse(OutboxRetention.isExpired(OUTBOX_TYPE_SOS_EMAIL, createdAtMs = 10_000L, nowMs = 5_000L))
        assertFalse(OutboxRetention.isExpired("meal.create", createdAtMs = 0L, nowMs = 30 * 24 * 60 * 60_000L))
    }
}
