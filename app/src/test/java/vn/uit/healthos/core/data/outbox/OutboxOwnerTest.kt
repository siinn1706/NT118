package vn.uit.healthos.core.data.outbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OutboxOwnerTest {

    @Test
    fun `an item queued while signed in belongs to the signed-in account`() {
        assertEquals("user-b", OutboxRepository.ownerFor(sessionUserId = "user-b", localDataOwner = "user-a"))
    }

    @Test
    fun `an item queued after the session expired belongs to the owner of the on-device data`() {
        assertEquals("user-a", OutboxRepository.ownerFor(sessionUserId = null, localDataOwner = "user-a"))
    }

    @Test
    fun `an item queued before any account signed in has no owner`() {
        assertNull(OutboxRepository.ownerFor(sessionUserId = null, localDataOwner = null))
    }
}
