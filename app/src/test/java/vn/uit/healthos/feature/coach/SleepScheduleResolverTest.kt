package vn.uit.healthos.feature.coach

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import vn.uit.healthos.feature.profile.SleepScheduleValue
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

class SleepScheduleResolverTest {

    private val zone = ZoneId.of("Asia/Ho_Chi_Minh")
    private val base = LocalDate.of(2026, 12, 1)

    private fun night(offsetDays: Long, bed: LocalTime, wake: LocalTime): SleepSample {
        val start = ZonedDateTime.of(base.plusDays(offsetDays), bed, zone)
        val wakeDate = if (wake.isBefore(bed)) base.plusDays(offsetDays + 1) else base.plusDays(offsetDays)
        return SleepSample(start, ZonedDateTime.of(wakeDate, wake, zone))
    }

    private fun t(h: Int, m: Int = 0) = LocalTime.of(h, m)

    @Test fun threeNightsAreEnough_andUseTheMedian() {
        val estimate = SleepScheduleMath.estimate(
            listOf(night(0, t(23), t(6, 30)), night(1, t(23, 30), t(7)), night(2, t(23, 15), t(6, 45))),
        )!!
        assertEquals(t(23, 15), estimate.bedtime)
        assertEquals(t(6, 45), estimate.wakeTime)
    }

    @Test fun twoNightsAreNotEnough() {
        assertNull(SleepScheduleMath.estimate(listOf(night(0, t(23), t(6, 30)), night(1, t(23), t(6, 30)))))
    }

    @Test fun napsDoNotCount() {
        val nap = SleepSample(
            ZonedDateTime.of(base, t(13), zone),
            ZonedDateTime.of(base, t(14), zone),
        )
        val estimate = SleepScheduleMath.estimate(
            listOf(nap, nap, night(0, t(23), t(6, 30)), night(1, t(23), t(6, 30))),
        )
        assertNull(estimate) // only two real nights
    }

    @Test fun sessionsThatCrossMidnightAverageAroundMidnight() {
        val estimate = SleepScheduleMath.estimate(
            listOf(night(0, t(23, 30), t(7)), night(1, t(0, 30), t(7, 30)), night(2, t(23, 45), t(7))),
        )!!
        // 23:30, 23:45 and 00:30 -> the median is 23:45, not a mid-afternoon time.
        assertEquals(t(23, 45), estimate.bedtime)
    }

    @Test fun medianOfAnEvenCountAveragesTheMiddlePair() {
        assertEquals(t(23, 30), SleepScheduleMath.circularMedian(listOf(t(23), t(0), t(23, 30), t(23, 30))))
    }

    @Test fun alarmInsideTheMorningWindowIsAWakeTime() {
        val at = ZonedDateTime.of(base, t(6, 15), zone).toInstant().toEpochMilli()
        assertEquals(t(6, 15), SleepScheduleMath.alarmWakeTime(at, zone))
    }

    @Test fun alarmOutsideTheMorningWindowIsIgnored() {
        for (hour in listOf(3, 11, 15, 22)) {
            val at = ZonedDateTime.of(base, t(hour), zone).toInstant().toEpochMilli()
            assertNull("$hour", SleepScheduleMath.alarmWakeTime(at, zone))
        }
        assertNull(SleepScheduleMath.alarmWakeTime(null, zone))
    }

    @Test fun thisAppsOwnAlarmIsNeverTakenAsTheWakeAlarm() {
        val medsAt = ZonedDateTime.of(base, t(8, 30), zone).toInstant().toEpochMilli()
        val own = "vn.uit.healthos"
        assertNull(SleepScheduleMath.filterWakeAlarmTriggerMs(medsAt, own, own))
        assertNull(SleepScheduleMath.alarmWakeTime(SleepScheduleMath.filterWakeAlarmTriggerMs(medsAt, own, own), zone))
    }

    @Test fun anotherAppsAlarmStillCountsAsTheWakeAlarm() {
        val clockAt = ZonedDateTime.of(base, t(6, 30), zone).toInstant().toEpochMilli()
        val own = "vn.uit.healthos"
        assertEquals(clockAt, SleepScheduleMath.filterWakeAlarmTriggerMs(clockAt, "com.google.android.deskclock", own))
        assertEquals(clockAt, SleepScheduleMath.filterWakeAlarmTriggerMs(clockAt, null, own))
        assertNull(SleepScheduleMath.filterWakeAlarmTriggerMs(null, "com.google.android.deskclock", own))
    }

    @Test fun phoneBeatsAccountBeatsDefault() {
        val phone = PhoneSleepEstimate(t(23, 30), t(7))
        val account = SleepScheduleValue("22:00", "06:00")

        val fromPhone = SleepScheduleMath.choose(true, phone, null, account)
        assertEquals(SleepSource.PHONE, fromPhone.source)
        assertEquals(t(23, 30), fromPhone.bedtime)

        val fromAccount = SleepScheduleMath.choose(true, null, null, account)
        assertEquals(SleepSource.ACCOUNT, fromAccount.source)
        assertEquals(t(22), fromAccount.bedtime)
        assertEquals(t(6), fromAccount.wakeTime)

        assertEquals(SleepWindow.Default, SleepScheduleMath.choose(true, null, null, null))
        assertEquals(SleepSource.DEFAULT, SleepWindow.Default.source)
        assertEquals(t(23), SleepWindow.Default.bedtime)
        assertEquals(t(6, 30), SleepWindow.Default.wakeTime)
    }

    @Test fun disablingThePhoneSourceSkipsIt() {
        val phone = PhoneSleepEstimate(t(23, 30), t(7))
        val window = SleepScheduleMath.choose(false, phone, t(6), SleepScheduleValue("22:00", "06:00"))
        assertEquals(SleepSource.ACCOUNT, window.source)
    }

    @Test fun aMorningAlarmRefinesOnlyThePhoneWakeTime() {
        val phone = PhoneSleepEstimate(t(23, 30), t(7))
        val window = SleepScheduleMath.choose(true, phone, t(6, 20), null)
        assertEquals(t(6, 20), window.wakeTime)
        assertEquals(t(23, 30), window.bedtime)
        val noPhone = SleepScheduleMath.choose(true, null, t(6, 20), null)
        assertEquals(SleepWindow.Default, noPhone)
    }

    @Test fun anInvalidAccountScheduleFallsBackToTheDefault() {
        assertEquals(SleepWindow.Default, SleepScheduleMath.choose(true, null, null, SleepScheduleValue("25:00", "06:00")))
    }
}
