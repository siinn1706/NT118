package vn.uit.healthos.feature.coach

import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.uit.healthos.testing.InMemoryPreferencesDataStore
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

class NotificationLogStoreTest {

    private val json = Json { ignoreUnknownKeys = true }
    private val zone = ZoneId.of("Asia/Ho_Chi_Minh")
    private val window = SleepWindow(LocalTime.of(23, 0), LocalTime.of(6, 30), SleepSource.DEFAULT)
    private val dataStore = InMemoryPreferencesDataStore()

    private suspend fun storedLog(): NotificationLog =
        json.decodeFromString(NotificationLog.serializer(), dataStore.data.first()[stringPreferencesKey("notification_log")]!!)

    private fun at(hour: Int, minute: Int = 0): ZonedDateTime =
        LocalDate.of(2026, 12, 14).atTime(hour, minute).atZone(zone)

    private fun inputs(now: ZonedDateTime, moment: CoachMoment = CoachMoment.HYDRATION_GAP, foreground: Boolean = false) =
        NudgeInputs(
            signedIn = true, masterEnabled = true, notificationsAllowed = true, appInForeground = foreground,
            now = now, sleepWindow = window,
            nudge = CoachNudge(
                moment = moment, title = "t", body = "b", action = CoachAction.NONE, source = CoachSource.LOCAL,
                validUntilMs = now.plusMinutes(30).toInstant().toEpochMilli(), facts = CoachFacts(),
                selectedAtMs = 0L, ownerUserId = "u1",
            ),
            nextDoseAtMs = null, log = NotificationLog(),
        )

    @Test fun concurrentClaimsForOneMomentSendOnce() = runBlocking {
        val decisions = List(8) {
            async(Dispatchers.Default) { NotificationLogStore.claim(dataStore, json, inputs(at(10))) }
        }.awaitAll()

        assertEquals(1, decisions.count { it == NudgeDecision.SEND })
        assertTrue(decisions.filter { it != NudgeDecision.SEND }.all { it == NudgeDecision.ALREADY_SENT })
    }

    @Test fun claimedSendIsRememberedForTheGap() = runBlocking {
        assertEquals(NudgeDecision.SEND, NotificationLogStore.claim(dataStore, json, inputs(at(10))))
        assertEquals(
            NudgeDecision.TOO_SOON,
            NotificationLogStore.claim(dataStore, json, inputs(at(10, 30), CoachMoment.MEAL_LUNCH)),
        )
    }

    @Test fun refusedClaimWritesNothing() = runBlocking {
        assertEquals(NudgeDecision.FOREGROUND, NotificationLogStore.claim(dataStore, json, inputs(at(10), foreground = true)))
        assertTrue(dataStore.data.first().asMap().isEmpty())
    }

    @Test fun clockRollbackLetsTheSameMomentSendAgain() = runBlocking {
        assertEquals(NudgeDecision.SEND, NotificationLogStore.claim(dataStore, json, inputs(at(14, 30), CoachMoment.MEAL_LUNCH)))
        assertEquals(
            NudgeDecision.ALREADY_SENT,
            NotificationLogStore.claim(dataStore, json, inputs(at(16, 30), CoachMoment.MEAL_LUNCH)),
        )

        NotificationLogStore.resetFutureLastSent(dataStore, json, at(9, 0).toInstant().toEpochMilli())

        assertEquals(0L, storedLog().lastSentAtMs)
        assertTrue(storedLog().sentMoments.isEmpty())
        assertEquals(
            NudgeDecision.SEND,
            NotificationLogStore.claim(dataStore, json, inputs(at(9, 10), CoachMoment.MEAL_LUNCH)),
        )
    }

    @Test fun clockRollbackLiftsTheDailyLimit() = runBlocking {
        val sends = listOf(
            at(8, 0) to CoachMoment.MEAL_BREAKFAST,
            at(10, 0) to CoachMoment.HYDRATION_GAP,
            at(12, 0) to CoachMoment.MEAL_LUNCH,
        )
        for ((time, moment) in sends) {
            assertEquals(NudgeDecision.SEND, NotificationLogStore.claim(dataStore, json, inputs(time, moment)))
        }
        assertEquals(
            NudgeDecision.DAILY_LIMIT,
            NotificationLogStore.claim(dataStore, json, inputs(at(18, 0), CoachMoment.MEAL_DINNER)),
        )

        NotificationLogStore.resetFutureLastSent(dataStore, json, at(7, 0).toInstant().toEpochMilli())

        assertEquals(
            NudgeDecision.SEND,
            NotificationLogStore.claim(dataStore, json, inputs(at(7, 30), CoachMoment.MEAL_DINNER)),
        )
    }

    @Test fun resetLeavesALogWithoutAFutureSendUntouched() = runBlocking {
        assertEquals(NudgeDecision.SEND, NotificationLogStore.claim(dataStore, json, inputs(at(10), CoachMoment.MEAL_LUNCH)))
        val before = storedLog()

        NotificationLogStore.resetFutureLastSent(dataStore, json, at(11).toInstant().toEpochMilli())

        assertEquals(before, storedLog())
        assertEquals(
            NudgeDecision.ALREADY_SENT,
            NotificationLogStore.claim(dataStore, json, inputs(at(13), CoachMoment.MEAL_LUNCH)),
        )
    }

    @Test fun resetFutureLastSentClearsTimestampAfterClockRollback() = runBlocking {
        assertEquals(NudgeDecision.SEND, NotificationLogStore.claim(dataStore, json, inputs(at(14, 30), CoachMoment.MEAL_LUNCH)))
        // Roll clock back to 09:00 and trigger clock-change handler.
        NotificationLogStore.resetFutureLastSent(dataStore, json, at(9, 0).toInstant().toEpochMilli())
        assertEquals(
            NudgeDecision.SEND,
            NotificationLogStore.claim(dataStore, json, inputs(at(9, 10), CoachMoment.HYDRATION_GAP)),
        )
    }
}
