package vn.uit.healthos.feature.coach

import androidx.core.app.NotificationCompat
import vn.uit.healthos.feature.widget.WidgetAccess
import vn.uit.healthos.feature.widget.WidgetPrivacy

/** How much a coach notification may show and what its buttons must check. */
data class CoachNotificationSpec(
    /** Nothing is sent at all (signed out). */
    val send: Boolean,
    val visibility: Int,
    /** The full title and text are used; otherwise only a generic line, also on the lock screen. */
    val revealDetails: Boolean,
    /** Buttons need the device to be unlocked first. */
    val requireActionAuth: Boolean,
    /**
     * Buttons that write data without opening the app ("+250 ml") are offered. Not with the app lock on: the receiver
     * refuses such writes then, so the button could only close the notification.
     */
    val inlineWrites: Boolean,
)

/**
 * Mirrors the medication reminder's privacy rules: health text only shows to a signed-in user whose app lock is off.
 * With the app lock on, the notification keeps a generic public version and its buttons ask for authentication.
 */
object CoachNotificationPolicy {

    fun resolve(signedIn: Boolean, appLockEnabled: Boolean): CoachNotificationSpec {
        val access = WidgetPrivacy.decide(signedIn = signedIn, appLockEnabled = appLockEnabled)
        return CoachNotificationSpec(
            send = access != WidgetAccess.SIGNED_OUT,
            visibility = NotificationCompat.VISIBILITY_PRIVATE,
            revealDetails = access == WidgetAccess.VISIBLE,
            requireActionAuth = access != WidgetAccess.VISIBLE,
            inlineWrites = access == WidgetAccess.VISIBLE,
        )
    }

    /** The text to show: [detailed] only when the spec allows it. */
    fun text(spec: CoachNotificationSpec, generic: String, detailed: () -> String): String =
        if (spec.revealDetails) detailed() else generic

    /** The channel a moment posts to; the four channels are the only per-type switches the user gets. */
    fun channelFor(moment: CoachMoment): CoachChannel? = when (moment) {
        CoachMoment.HYDRATION_GAP, CoachMoment.HEAT_HYDRATION -> CoachChannel.WATER
        CoachMoment.MEAL_BREAKFAST, CoachMoment.MEAL_LUNCH, CoachMoment.MEAL_DINNER -> CoachChannel.MEAL
        CoachMoment.BEDTIME_WINDDOWN -> CoachChannel.BEDTIME
        CoachMoment.PRE_EVENT_FUEL -> CoachChannel.PRE_EVENT
        CoachMoment.MOVE_NUDGE, CoachMoment.MORNING_BRIEF, CoachMoment.DAY_RECAP, CoachMoment.STEADY -> null
    }
}

enum class CoachChannel(val id: String) {
    WATER("coach_water"),
    MEAL("coach_meal"),
    BEDTIME("coach_bedtime"),
    PRE_EVENT("coach_pre_event"),
}
