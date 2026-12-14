package vn.uit.healthos.feature.coach

/** The phone-written sentence for a moment. */
internal data class LocalText(val title: String, val body: String, val action: CoachAction)

/**
 * The rules for turning a fresh moment pick into the stored nudge, and a server reply into an upgrade of it. Pure, so
 * the race handling can be tested without Android.
 */
internal object CoachNudgeReducer {

    data class Reduction(val nudge: CoachNudge, val momentChanged: Boolean)

    /**
     * Keeps the stored nudge (and any server wording on it) while the moment is unchanged; only its facts and expiry
     * move. A different moment, another account's nudge, or one that already expired starts a new LOCAL nudge.
     */
    fun reduce(
        existing: CoachNudge?,
        pick: CoachMomentPick,
        userId: String,
        nowMs: Long,
        localText: (CoachMoment, CoachFacts) -> LocalText,
    ): Reduction {
        val continues = existing != null &&
            existing.ownerUserId == userId &&
            existing.moment == pick.moment &&
            nowMs <= existing.validUntilMs
        if (continues && existing != null) {
            val updated = if (existing.source == CoachSource.LOCAL) {
                val text = localText(pick.moment, pick.facts)
                existing.copy(title = text.title, body = text.body, action = text.action)
            } else {
                existing
            }
            return Reduction(
                updated.copy(facts = pick.facts, validUntilMs = pick.validUntilMs, computedAtMs = nowMs),
                momentChanged = false,
            )
        }
        val text = localText(pick.moment, pick.facts)
        return Reduction(
            CoachNudge(
                moment = pick.moment,
                title = text.title,
                body = text.body,
                action = text.action,
                source = CoachSource.LOCAL,
                validUntilMs = pick.validUntilMs,
                facts = pick.facts,
                selectedAtMs = nowMs,
                ownerUserId = userId,
            ),
            momentChanged = true,
        )
    }

    /** The steady line has nothing worth a model call; every other moment is upgraded once per selection. */
    fun wantsAi(moment: CoachMoment): Boolean = moment != CoachMoment.STEADY

    /**
     * The nudge with the server's wording, or null when the reply no longer applies: the user changed, or the moment
     * was re-selected while the request was in flight.
     */
    fun applyAi(
        current: CoachNudge?,
        sentFingerprint: String,
        userId: String,
        reply: CoachNudgeResponseDto,
    ): CoachNudge? {
        if (current == null || current.ownerUserId != userId || current.fingerprint != sentFingerprint) return null
        return current.copy(
            title = reply.title,
            body = reply.body,
            action = CoachAction.fromWire(reply.action),
            source = if (reply.source.equals("ai", ignoreCase = true)) CoachSource.AI else CoachSource.RULE,
            disclaimer = reply.disclaimer,
        )
    }
}
