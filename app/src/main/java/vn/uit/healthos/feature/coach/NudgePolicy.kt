package vn.uit.healthos.feature.coach

import kotlinx.serialization.Serializable
import java.time.ZonedDateTime

/** What was already sent in the coach's current day, plus when the last one went out. */
@Serializable
data class NotificationLog(
    val coachDay: String = "",
    val sentMoments: List<String> = emptyList(),
    val lastSentAtMs: Long = 0L,
) {
    /** The log as it stands for [day]: a new coach day starts with nothing sent (the last send time is kept). */
    fun forDay(day: String): NotificationLog = if (coachDay == day) this else copy(coachDay = day, sentMoments = emptyList())
}

enum class NudgeDecision {
    SEND,
    SIGNED_OUT,
    DISABLED,
    NOT_ALLOWED,
    NOT_NOTIFIABLE,
    EXPIRED,
    ASLEEP,
    FOREGROUND,
    DOSE_SOON,
    TOO_SOON,
    ALREADY_SENT,
    DAILY_LIMIT,
}

/** Everything the decision needs, read once so the decision itself is a pure function. */
data class NudgeInputs(
    val signedIn: Boolean,
    val masterEnabled: Boolean,
    /** The system lets this app post notifications at all. */
    val notificationsAllowed: Boolean,
    val appInForeground: Boolean,
    val now: ZonedDateTime,
    val sleepWindow: SleepWindow,
    val nudge: CoachNudge,
    /** When the next open dose is due, if any. */
    val nextDoseAtMs: Long?,
    val log: NotificationLog,
)

/**
 * Decides whether a nudge may become a push notification. The limits keep it from turning into spam: at most
 * [MAX_PER_DAY] a coach day, [MIN_GAP_MS] apart, once per moment, never while the user sleeps, never over a medication
 * reminder. The last daily slot is kept for the bedtime wind-down, which is also exempt from the gap.
 */
object NudgePolicy {
    const val MAX_PER_DAY = 4
    const val MIN_GAP_MS = 90 * 60_000L
    const val DOSE_BUFFER_MS = 30 * 60_000L

    val NOTIFIABLE: Set<CoachMoment> = setOf(
        CoachMoment.HYDRATION_GAP,
        CoachMoment.HEAT_HYDRATION,
        CoachMoment.PRE_EVENT_FUEL,
        CoachMoment.MEAL_BREAKFAST,
        CoachMoment.MEAL_LUNCH,
        CoachMoment.MEAL_DINNER,
        CoachMoment.BEDTIME_WINDDOWN,
    )

    fun decide(input: NudgeInputs): NudgeDecision {
        val nudge = input.nudge
        val nowMs = input.now.toInstant().toEpochMilli()
        val bedtime = nudge.moment == CoachMoment.BEDTIME_WINDDOWN
        val log = input.log.forDay(dayKey(input))
        return when {
            !input.signedIn -> NudgeDecision.SIGNED_OUT
            !input.masterEnabled -> NudgeDecision.DISABLED
            !input.notificationsAllowed -> NudgeDecision.NOT_ALLOWED
            nudge.moment !in NOTIFIABLE -> NudgeDecision.NOT_NOTIFIABLE
            nowMs > nudge.validUntilMs -> NudgeDecision.EXPIRED
            !CoachMomentSelector.awakeSpan(input.now, input.sleepWindow).awake(input.now) -> NudgeDecision.ASLEEP
            input.appInForeground -> NudgeDecision.FOREGROUND
            input.nextDoseAtMs != null && input.nextDoseAtMs <= nowMs + DOSE_BUFFER_MS -> NudgeDecision.DOSE_SOON
            nudge.moment.name in log.sentMoments -> NudgeDecision.ALREADY_SENT
            !bedtime && (nowMs - log.lastSentAtMs) in 0 until MIN_GAP_MS -> NudgeDecision.TOO_SOON
            log.sentMoments.size >= (if (bedtime) MAX_PER_DAY else MAX_PER_DAY - 1) -> NudgeDecision.DAILY_LIMIT
            else -> NudgeDecision.SEND
        }
    }

    /** The log after sending [moment] now. */
    fun record(log: NotificationLog, day: String, moment: CoachMoment, nowMs: Long): NotificationLog {
        val today = log.forDay(day)
        return today.copy(sentMoments = today.sentMoments + moment.name, lastSentAtMs = nowMs)
    }

    fun dayKey(input: NudgeInputs): String = coachDay(input.now, input.sleepWindow).toString()
}
