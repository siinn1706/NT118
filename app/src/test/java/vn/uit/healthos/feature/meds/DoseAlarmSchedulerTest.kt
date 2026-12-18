package vn.uit.healthos.feature.meds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

class DoseAlarmSchedulerTest {

    private val zone = ZoneId.of("Asia/Ho_Chi_Minh")

    private fun localMs(dateTime: String): Long =
        LocalDateTime.parse(dateTime).atZone(zone).toInstant().toEpochMilli()

    private fun localDate(ms: Long): LocalDate = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()

    private fun dose(
        scheduledAtMs: Long,
        status: String = "pending",
        snoozedUntilMs: Long? = null,
    ) = DoseCacheEntity(
        occurrenceId = "occ-1",
        reminderId = "rem-1",
        planId = "plan-1",
        planName = "Metformin",
        strength = "500 mg",
        scheduledAtMs = scheduledAtMs,
        status = status,
        snoozedUntilMs = snoozedUntilMs,
    )

    @Test
    fun doseJustAfterMidnightStillRingsAtItsLocalTime() {
        val now = localMs("2026-12-08T23:50:00")
        val scheduled = localMs("2026-12-09T00:05:00")

        val trigger = DoseAlarmScheduler.alarmTriggerAt(dose(scheduled), now)

        assertEquals(scheduled, trigger)
        assertEquals(LocalDate.parse("2026-12-09"), localDate(trigger!!))
    }

    @Test
    fun snoozeLateAtNightLandsOnTheNextLocalDay() {
        val now = localMs("2026-12-08T23:55:00")

        val trigger = DoseAlarmScheduler.snoozeTriggerAt(now, minutes = 10)

        assertEquals(localMs("2026-12-09T00:05:00"), trigger)
        assertEquals(LocalDate.parse("2026-12-09"), localDate(trigger))
    }

    @Test
    fun snoozeAcrossMidnightReplacesTheScheduledTime() {
        val now = localMs("2026-12-08T23:58:00")
        val snoozedUntil = localMs("2026-12-09T00:08:00")
        val dose = dose(localMs("2026-12-08T23:45:00"), status = "snoozed", snoozedUntilMs = snoozedUntil)

        assertEquals(snoozedUntil, DoseAlarmScheduler.alarmTriggerAt(dose, now))
    }

    @Test
    fun doseAlreadyPastDoesNotRing() {
        val now = localMs("2026-12-09T00:01:00")

        assertNull(DoseAlarmScheduler.alarmTriggerAt(dose(localMs("2026-12-08T23:59:00")), now))
    }

    @Test
    fun closedDosesNeverRing() {
        val now = localMs("2026-12-08T20:00:00")
        val later = localMs("2026-12-08T21:00:00")

        listOf("done", "skipped", "missed", "cancelled", "").forEach { status ->
            assertNull(status, DoseAlarmScheduler.alarmTriggerAt(dose(later, status = status), now))
        }
    }
}
