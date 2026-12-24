package vn.uit.healthos.feature.meds

import androidx.annotation.StringRes
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import vn.uit.healthos.R

/** What a reminder is for. Every type rings; only [MEDICINE] counts as a dose in the timeline, widgets and adherence. */
enum class ReminderType(
    val wire: String,
    @param:StringRes val label: Int,
    @param:StringRes val alarmTitle: Int,
    @param:StringRes val alarmPrivateBody: Int,
    @param:StringRes val doneAction: Int,
) {
    MEDICINE(
        wire = MEDICINE_TYPE_WIRE,
        label = R.string.reminder_type_medicine,
        alarmTitle = R.string.meds_alarm_title,
        alarmPrivateBody = R.string.meds_alarm_private_body,
        doneAction = R.string.meds_action_taken,
    ),
    EXERCISE(
        wire = "exercise",
        label = R.string.reminder_type_exercise,
        alarmTitle = R.string.reminder_alarm_title_exercise,
        alarmPrivateBody = R.string.reminder_alarm_private_body,
        doneAction = R.string.reminder_action_done,
    ),
    APPOINTMENT(
        wire = "appointment",
        label = R.string.reminder_type_appointment,
        alarmTitle = R.string.reminder_alarm_title_appointment,
        alarmPrivateBody = R.string.reminder_alarm_private_body,
        doneAction = R.string.reminder_action_done,
    ),
    ;

    companion object {
        /** Null for a type this version does not know. */
        fun of(wire: String): ReminderType? = entries.firstOrNull { it.wire == wire }
    }
}

/** [ReminderType.MEDICINE] as stored in `dose_cache.type`; a constant so Room annotations can use it. */
internal const val MEDICINE_TYPE_WIRE = "medicine"

/** A reminder rule as listed by `GET /v1/reminders`. */
@Serializable
data class ReminderDto(
    val id: String,
    val type: String,
    val title: String,
    val time: String,
    val repeat: String = "once",
    val done: Boolean = false,
    @SerialName("next_occurrence_at") val nextOccurrenceAt: String? = null,
    @SerialName("medication_plan_id") val medicationPlanId: String? = null,
) {
    /** Belongs to no medication plan and still has a time to ring, so it needs its own place to be seen and deleted. */
    val isStandalone: Boolean
        get() = medicationPlanId == null && !done && (repeat != "once" || nextOccurrenceAt != null)

    @get:StringRes
    val repeatLabel: Int
        get() = when (repeat) {
            "daily" -> R.string.reminder_repeat_daily
            "weekly" -> R.string.reminder_repeat_weekly
            "monthly" -> R.string.reminder_repeat_monthly
            else -> R.string.reminder_repeat_once
        }
}
