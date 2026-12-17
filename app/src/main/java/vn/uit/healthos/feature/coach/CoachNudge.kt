package vn.uit.healthos.feature.coach

import kotlinx.serialization.Serializable

enum class CoachAction {
    LOG_WATER,
    LOG_MEAL,
    OPEN_CHAT,
    WALK,
    SLEEP_HYGIENE,
    NONE,
    ;

    companion object {
        /** Maps the server's wire value; anything unknown becomes [NONE] so a new server action never crashes. */
        fun fromWire(value: String?): CoachAction = when (value) {
            "log_water" -> LOG_WATER
            "log_meal" -> LOG_MEAL
            "open_chat" -> OPEN_CHAT
            "walk" -> WALK
            "sleep_hygiene" -> SLEEP_HYGIENE
            else -> NONE
        }
    }
}

/** LOCAL is written on the phone, RULE is the server's fixed wording, AI is model-written wording. */
enum class CoachSource { LOCAL, RULE, AI }

/**
 * The one sentence every surface shows. [selectedAtMs] is when [moment] was chosen; together they identify this
 * nudge, so a late AI reply can tell that the moment has moved on.
 */
@Serializable
data class CoachNudge(
    val moment: CoachMoment,
    val title: String,
    val body: String,
    val action: CoachAction,
    val source: CoachSource,
    val validUntilMs: Long,
    val facts: CoachFacts,
    val selectedAtMs: Long,
    val ownerUserId: String,
    val disclaimer: String = "",
    /** When [facts] were last read; relative figures such as the minutes until an event count from here. */
    val computedAtMs: Long = selectedAtMs,
) {
    val fingerprint: String get() = "${moment.name}@$selectedAtMs"
}
