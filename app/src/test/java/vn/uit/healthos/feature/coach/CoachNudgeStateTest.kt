package vn.uit.healthos.feature.coach

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import vn.uit.healthos.core.data.session.SessionTokens
import vn.uit.healthos.core.data.session.TokenStore
import vn.uit.healthos.testing.InMemoryPreferencesDataStore
import java.io.File
import java.util.Collections
import java.util.UUID

class CoachNudgeStateTest {

    @get:Rule val tmp = TemporaryFolder()

    private class FakeTokenStore(userId: String?) : TokenStore {
        private val state = MutableStateFlow(userId?.let(::tokensFor))
        override val tokens: Flow<SessionTokens?> = state
        override fun current(): SessionTokens? = state.value
        override suspend fun save(tokens: SessionTokens) { state.value = tokens }
        override suspend fun clear() { state.value = null }
        override suspend fun replaceIfCurrent(expectedRefreshToken: String, next: SessionTokens) = false
        override suspend fun clearIfCurrent(expectedRefreshToken: String?) = false
        fun signIn(userId: String) { state.value = tokensFor(userId) }

        companion object {
            fun tokensFor(userId: String) = SessionTokens("access-$userId", "refresh-$userId", userId)
        }
    }

    private val json = Json { ignoreUnknownKeys = true }
    private val tokens = FakeTokenStore("u1")
    private val dataStore = InMemoryPreferencesDataStore()
    private val state = CoachNudgeState(dataStore, tokens, json)

    /** Owns the file-backed store of the smoke test; null for the in-memory tests. */
    private var fileStoreScope: CoroutineScope? = null

    @After
    fun tearDown() = runBlocking {
        // Join the store's writer before TemporaryFolder deletes the directory, so no write races the cleanup.
        fileStoreScope?.coroutineContext?.get(Job)?.cancelAndJoin()
        Unit
    }

    private fun nudge(owner: String, selectedAt: Long = 1_000L) = CoachNudge(
        moment = CoachMoment.HYDRATION_GAP, title = "t", body = "b", action = CoachAction.LOG_WATER,
        source = CoachSource.LOCAL, validUntilMs = 60_000L, facts = CoachFacts(), selectedAtMs = selectedAt,
        ownerUserId = owner,
    )

    private suspend fun storeIsEmpty() = dataStore.data.first().asMap().isEmpty()

    @Test fun fileBackedStoreKeepsTheSignedInUsersNudge() = runBlocking {
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob()).also { fileStoreScope = it }
        val fileStore: DataStore<Preferences> = PreferenceDataStoreFactory.create(scope = scope) {
            File(tmp.root, "coach-${UUID.randomUUID()}.preferences_pb")
        }
        val fileState = CoachNudgeState(fileStore, tokens, json)

        assertEquals(true, fileState.forSignedInUser { write(nudge(userId)) })

        assertEquals("u1", fileState.observe().first()?.ownerUserId)
        assertFalse(fileStore.data.first().asMap().isEmpty())
    }

    @Test fun signedOutRunsNothing() = runBlocking {
        tokens.clear()
        var ran = false
        assertNull(state.forSignedInUser { ran = true })
        assertFalse(ran)
    }

    @Test fun writeAfterSignOutIsDropped() = runBlocking {
        val written = state.forSignedInUser {
            tokens.clear()
            write(nudge(userId))
        }
        assertEquals(false, written)
        assertTrue(storeIsEmpty())
    }

    @Test fun replyForPreviousAccountIsDroppedAfterSwitch() = runBlocking {
        val marked = state.forSignedInUser {
            tokens.signIn("u2")
            markAsked(nudge(userId).fingerprint)
        }
        assertEquals(false, marked)
        assertTrue(storeIsEmpty())
    }

    @Test fun clearWaitsForRunningUpdateThenWipesIt() = runBlocking {
        val order = Collections.synchronizedList(mutableListOf<String>())
        val entered = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val update = launch(Dispatchers.Default) {
            state.forSignedInUser {
                entered.complete(Unit)
                gate.await()
                write(nudge(userId))
                order += "write"
            }
        }
        entered.await()
        val clear = launch(Dispatchers.Default) { state.clear { order += "stop" } }
        delay(100)
        assertFalse("clear must wait for the running update", clear.isCompleted)

        gate.complete(Unit)
        joinAll(update, clear)

        assertEquals(listOf("write", "stop"), order)
        assertTrue(storeIsEmpty())
    }

    @Test fun lateServerReplyAfterSignOutLeavesWipedStoreEmpty() = runBlocking {
        state.forSignedInUser { write(nudge(userId)) }
        tokens.clear()
        state.clear {}

        // What upgradeWithAi does once its request returns after the sign-out.
        val result = state.forSignedInUser { if (userId == "u1") markAsked(nudge("u1").fingerprint) }

        assertNull(result)
        assertTrue(storeIsEmpty())
    }

    @Test fun observeHidesAnotherAccountsNudge() = runBlocking {
        state.forSignedInUser { write(nudge(userId)) }
        assertEquals("u1", state.observe().first()?.ownerUserId)
        tokens.signIn("u2")
        assertNull(state.observe().first())
    }
}
