package vn.uit.healthos.feature.coach

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import vn.uit.healthos.core.data.session.TokenStore

/**
 * The stored nudge and its lock. Every read-then-write of the coach's state runs inside [forSignedInUser], and every
 * write checks that the account it was computed for is still signed in, so a recompute, a late server reply and a
 * sign-out wipe can never interleave or revive a previous account's data.
 */
internal class CoachNudgeState(
    private val dataStore: DataStore<Preferences>,
    private val tokenStore: TokenStore,
    private val json: Json,
) {
    private val mutex = Mutex()

    /** The signed-in user's nudge, or null before the first computation and while signed out. */
    fun observe(): Flow<CoachNudge?> =
        combine(dataStore.data, tokenStore.tokens) { prefs, tokens ->
            prefs[NUDGE_KEY]?.let(::decode)?.takeIf { it.ownerUserId == tokens?.userId }
        }.distinctUntilChanged()

    /** Runs [block] under the lock for the signed-in user; returns null without running it while signed out. */
    suspend fun <T> forSignedInUser(block: suspend Session.() -> T): T? = mutex.withLock {
        val userId = tokenStore.current()?.userId ?: return null
        Session(userId).block()
    }

    /** Waits for any running update, runs [stopBackground], then wipes everything the coach stored. */
    suspend fun clear(stopBackground: suspend () -> Unit) {
        mutex.withLock {
            stopBackground()
            dataStore.edit { it.clear() }
        }
    }

    inner class Session(val userId: String) {
        suspend fun read(): CoachNudge? = dataStore.data.first()[NUDGE_KEY]?.let(::decode)

        suspend fun askedFingerprint(): String? = dataStore.data.first()[ASKED_KEY]

        /** False, and nothing written, when the account changed since this session began. */
        suspend fun write(nudge: CoachNudge): Boolean =
            guardedEdit { it[NUDGE_KEY] = json.encodeToString(CoachNudge.serializer(), nudge) }

        /** Records that [fingerprint] was already sent to the server, unless the account changed meanwhile. */
        suspend fun markAsked(fingerprint: String): Boolean = guardedEdit { it[ASKED_KEY] = fingerprint }

        private suspend fun guardedEdit(change: (MutablePreferences) -> Unit): Boolean {
            if (tokenStore.current()?.userId != userId) return false
            dataStore.edit(change)
            return true
        }
    }

    private fun decode(raw: String): CoachNudge? =
        runCatching { json.decodeFromString(CoachNudge.serializer(), raw) }.getOrNull()

    private companion object {
        val NUDGE_KEY = stringPreferencesKey("nudge")
        val ASKED_KEY = stringPreferencesKey("ai_asked_fingerprint")
    }
}
