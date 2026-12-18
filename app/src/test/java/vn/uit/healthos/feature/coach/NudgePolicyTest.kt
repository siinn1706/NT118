package vn.uit.healthos.feature.coach

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

class NudgePolicyTest {

    private val zone = ZoneId.of("Asia/Ho_Chi_Minh")
    private val day = LocalDate.of(2026, 12, 14)
    private val window = SleepWindow(LocalTime.of(23, 0), LocalTime.of(6, 30), SleepSource.DEFAULT)

    private fun at(hour: Int, minute: Int = 0, date: LocalDate = day): ZonedDateTime = date.atTime(hour, minute).atZone(zone)

    private fun nudge(moment: CoachMoment, validUntil: ZonedDateTime) = CoachNudge(
        moment = moment, title = "t", body = "b", action = CoachAction.NONE, source = CoachSource.LOCAL,
        validUntilMs = validUntil.toInstant().toEpochMilli(), facts = CoachFacts(), selectedAtMs = 0L, ownerUserId = "u",
    )

    private fun inputs(
        now: ZonedDateTime,
        moment: CoachMoment = CoachMoment.HYDRATION_GAP,
        signedIn: Boolean = true,
        enabled: Boolean = true,
        allowed: Boolean = true,
        foreground: Boolean = false,
        dose: Long? = null,
        log: NotificationLog = NotificationLog(),
        window: SleepWindow = this.window,
        validUntil: ZonedDateTime = now.plusMinutes(30),
    ) = NudgeInputs(
        signedIn = signedIn, masterEnabled = enabled, notificationsAllowed = allowed, appInForeground = foreground,
        now = now, sleepWindow = window, nudge = nudge(moment, validUntil), nextDoseAtMs = dose, log = log,
    )

    private fun ms(t: ZonedDateTime) = t.toInstant().toEpochMilli()

    @Test fun plainCaseSends() = assertEquals(NudgeDecision.SEND, NudgePolicy.decide(inputs(at(10))))

    @Test fun signedOutAndDisabledNeverSend() {
        assertEquals(NudgeDecision.SIGNED_OUT, NudgePolicy.decide(inputs(at(10), signedIn = false)))
        assertEquals(NudgeDecision.DISABLED, NudgePolicy.decide(inputs(at(10), enabled = false)))
        assertEquals(NudgeDecision.NOT_ALLOWED, NudgePolicy.decide(inputs(at(10), allowed = false)))
    }

    @Test fun onlyListedMomentsNotify() {
        assertEquals(NudgeDecision.NOT_NOTIFIABLE, NudgePolicy.decide(inputs(at(10), moment = CoachMoment.STEADY)))
        assertEquals(NudgeDecision.NOT_NOTIFIABLE, NudgePolicy.decide(inputs(at(10), moment = CoachMoment.MOVE_NUDGE)))
        assertEquals(NudgeDecision.SEND, NudgePolicy.decide(inputs(at(12), moment = CoachMoment.MEAL_LUNCH)))
    }

    @Test fun expiredNudgeIsDropped() {
        val now = at(10)
        assertEquals(NudgeDecision.EXPIRED, NudgePolicy.decide(inputs(now, validUntil = now.minusMinutes(1))))
    }

    @Test fun nothingIsSentWhileAsleep() {
        assertEquals(NudgeDecision.ASLEEP, NudgePolicy.decide(inputs(at(3))))
        assertEquals(NudgeDecision.ASLEEP, NudgePolicy.decide(inputs(at(23, 30))))
    }

    @Test fun foregroundAppIsNotInterrupted() =
        assertEquals(NudgeDecision.FOREGROUND, NudgePolicy.decide(inputs(at(10), foreground = true)))

    @Test fun upcomingOrOverdueDoseHoldsTheNudgeBack() {
        val now = at(10)
        assertEquals(NudgeDecision.DOSE_SOON, NudgePolicy.decide(inputs(now, dose = ms(now.plusMinutes(30)))))
        assertEquals(NudgeDecision.DOSE_SOON, NudgePolicy.decide(inputs(now, dose = ms(now.minusMinutes(20)))))
        assertEquals(NudgeDecision.SEND, NudgePolicy.decide(inputs(now, dose = ms(now.plusMinutes(31)))))
    }

    @Test fun ninetyMinuteGapBetweenNotifications() {
        val last = at(10)
        val log = NotificationLog("2026-12-14", listOf("MEAL_BREAKFAST"), ms(last))
        assertEquals(NudgeDecision.TOO_SOON, NudgePolicy.decide(inputs(last.plusMinutes(89), log = log)))
        assertEquals(NudgeDecision.SEND, NudgePolicy.decide(inputs(last.plusMinutes(90), log = log)))
    }

    @Test fun eachMomentIsSentOncePerCoachDay() {
        val log = NotificationLog("2026-12-14", listOf("HYDRATION_GAP"), ms(at(8)))
        assertEquals(NudgeDecision.ALREADY_SENT, NudgePolicy.decide(inputs(at(14), log = log)))
        val nextDay = NotificationLog("2026-12-13", listOf("HYDRATION_GAP"), ms(at(8, date = day.minusDays(1))))
        assertEquals(NudgeDecision.SEND, NudgePolicy.decide(inputs(at(14), log = nextDay)))
    }

    @Test fun dailyLimitKeepsTheLastSlotForBedtime() {
        val three = NotificationLog("2026-12-14", listOf("MEAL_BREAKFAST", "HYDRATION_GAP", "MEAL_LUNCH"), ms(at(12)))
        assertEquals(NudgeDecision.DAILY_LIMIT, NudgePolicy.decide(inputs(at(18), moment = CoachMoment.MEAL_DINNER, log = three)))
        assertEquals(NudgeDecision.SEND, NudgePolicy.decide(inputs(at(22, 20), moment = CoachMoment.BEDTIME_WINDDOWN, log = three)))
        val four = three.copy(sentMoments = three.sentMoments + "MEAL_DINNER")
        assertEquals(NudgeDecision.DAILY_LIMIT, NudgePolicy.decide(inputs(at(22, 20), moment = CoachMoment.BEDTIME_WINDDOWN, log = four)))
    }

    @Test fun bedtimeIgnoresTheGapButNotAnEarlierBedtime() {
        val log = NotificationLog("2026-12-14", listOf("MEAL_DINNER"), ms(at(22)))
        assertEquals(NudgeDecision.SEND, NudgePolicy.decide(inputs(at(22, 10), moment = CoachMoment.BEDTIME_WINDDOWN, log = log)))
    }

    @Test fun bedtimePastMidnightIsSentOnceAcrossTheDateChange() {
        val lateWindow = SleepWindow(LocalTime.of(0, 30), LocalTime.of(7, 0), SleepSource.ACCOUNT)
        val first = inputs(at(23, 45), moment = CoachMoment.BEDTIME_WINDDOWN, window = lateWindow)
        assertEquals(NudgeDecision.SEND, NudgePolicy.decide(first))
        val log = NudgePolicy.record(NotificationLog(), NudgePolicy.dayKey(first), CoachMoment.BEDTIME_WINDDOWN, ms(at(23, 45)))
        val afterMidnight = inputs(at(0, 5, day.plusDays(1)), moment = CoachMoment.BEDTIME_WINDDOWN, window = lateWindow, log = log)
        assertEquals(NudgeDecision.ALREADY_SENT, NudgePolicy.decide(afterMidnight))
    }

    @Test fun aSecondRunAfterARecordedSendDoesNotSendAgain() {
        val now = at(10)
        val first = inputs(now)
        assertEquals(NudgeDecision.SEND, NudgePolicy.decide(first))
        val log = NudgePolicy.record(first.log, NudgePolicy.dayKey(first), CoachMoment.HYDRATION_GAP, ms(now))
        assertEquals(NudgeDecision.ALREADY_SENT, NudgePolicy.decide(inputs(now.plusSeconds(1), log = log)))
    }

    @Test fun clockRollbackDoesNotBlockNotificationsAsTooSoon() {
        // Sent earlier when the device clock was jumped forward to 14:30, then rolled back to 09:00.
        val futureLog = NotificationLog("2026-12-14", listOf("MEAL_LUNCH"), ms(at(14, 30)))
        assertEquals(
            NudgeDecision.SEND,
            NudgePolicy.decide(inputs(at(9, 0), moment = CoachMoment.HYDRATION_GAP, log = futureLog)),
        )
    }
}
