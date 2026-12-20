package vn.uit.healthos.feature.coach

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.serialization.json.Json

/** The coach's notification send log, kept in the coach store so sign-out wipes it with everything else. */
internal object NotificationLogStore {
    private val LOG_KEY = stringPreferencesKey("notification_log")

    /**
     * Decides on [inputs] against the stored log and, when the answer is [NudgeDecision.SEND], records the send in the
     * same edit. DataStore runs edits one at a time, so of two concurrent claims for one moment only one can win.
     */
    suspend fun claim(dataStore: DataStore<Preferences>, json: Json, inputs: NudgeInputs): NudgeDecision {
        var decision = NudgeDecision.SIGNED_OUT
        dataStore.edit { stored ->
            val log = stored[LOG_KEY]
                ?.let { runCatching { json.decodeFromString(NotificationLog.serializer(), it) }.getOrNull() }
                ?: NotificationLog()
            decision = NudgePolicy.decide(inputs.copy(log = log))
            if (decision == NudgeDecision.SEND) {
                val nowMs = inputs.now.toInstant().toEpochMilli()
                val updated = NudgePolicy.record(log, NudgePolicy.dayKey(inputs), inputs.nudge.moment, nowMs)
                stored[LOG_KEY] = json.encodeToString(NotificationLog.serializer(), updated)
            }
        }
        return decision
    }

    /**
     * After a clock rollback that left [NotificationLog.lastSentAtMs] in the future relative to [nowMs], clears it and
     * the moments recorded as sent, so the rolled-back day can send again instead of reporting them as already sent or
     * over the daily limit. A log whose last send is not in the future is left untouched.
     */
    suspend fun resetFutureLastSent(dataStore: DataStore<Preferences>, json: Json, nowMs: Long) {
        dataStore.edit { stored ->
            val raw = stored[LOG_KEY] ?: return@edit
            val log = runCatching { json.decodeFromString(NotificationLog.serializer(), raw) }.getOrNull()
                ?: return@edit
            if (log.lastSentAtMs > nowMs) {
                stored[LOG_KEY] = json.encodeToString(NotificationLog.serializer(), log.copy(lastSentAtMs = 0L, sentMoments = emptyList()))
            }
        }
    }
}
