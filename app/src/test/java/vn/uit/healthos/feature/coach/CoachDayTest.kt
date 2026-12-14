package vn.uit.healthos.feature.coach

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

class CoachDayTest {
    private val zone = ZoneId.of("Asia/Ho_Chi_Minh")
    private val window = SleepWindow(LocalTime.of(0, 30), LocalTime.of(6, 30), SleepSource.ACCOUNT)

    private fun day(date: LocalDate, hour: Int, minute: Int) = coachDay(date.atTime(hour, minute).atZone(zone), window)

    @Test fun afterWakeIsTheSameDay() =
        assertEquals(LocalDate.of(2026, 12, 14), day(LocalDate.of(2026, 12, 14), 6, 30))

    @Test fun lateEveningIsTheSameDay() =
        assertEquals(LocalDate.of(2026, 12, 14), day(LocalDate.of(2026, 12, 14), 23, 59))

    @Test fun pastMidnightBeforeWakeBelongsToThePreviousDay() {
        assertEquals(LocalDate.of(2026, 12, 14), day(LocalDate.of(2026, 12, 15), 0, 10))
        assertEquals(LocalDate.of(2026, 12, 14), day(LocalDate.of(2026, 12, 15), 6, 29))
    }

    @Test fun defaultWindowRollsOverAtWakeTime() {
        val w = SleepWindow.Default
        assertEquals(LocalDate.of(2026, 12, 13), coachDay(LocalDate.of(2026, 12, 14).atTime(5, 0).atZone(zone), w))
        assertEquals(LocalDate.of(2026, 12, 14), coachDay(LocalDate.of(2026, 12, 14).atTime(6, 30).atZone(zone), w))
    }
}
