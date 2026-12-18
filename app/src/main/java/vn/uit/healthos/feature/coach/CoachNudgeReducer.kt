package vn.uit.healthos.feature.coach

import vn.uit.healthos.feature.climate.OutdoorWarning

/** The phone-written sentence for a moment. */
internal data class LocalText(val title: String, val body: String, val action: CoachAction)

/**
 * The rules for turning a fresh moment pick into the stored nudge, and a server reply into an upgrade of it. Pure, so
 * the race handling can be tested without Android.
 */
internal object CoachNudgeReducer {

    private const val WATER_BUCKET_ML = 250
    private const val KCAL_BUCKET = 100
    private const val STEPS_BUCKET = 1_000

    data class Reduction(val nudge: CoachNudge, val momentChanged: Boolean)

    private data class MaterialFactsBucket(
        val waterBucket: Int?,
        val kcalLeftBucket: Int?,
        val stepsBucket: Int?,
        val mealsLogged: List<MealSlot>,
        val indoorOnly: Boolean,
        val outdoorWarning: OutdoorWarning,
        val eventKind: EventKind?,
    )

    /**
     * Coarse bucket digest of material facts only; strictly excludes minute-drifting fields
     * (`minutesSinceWater`, `eventStartsInMin`) so AI re-upgrades only run on meaningful data changes.
     */
    internal fun materialFactsBucket(facts: CoachFacts): Any = MaterialFactsBucket(
        waterBucket = facts.waterMl?.let { Math.floorDiv(it, WATER_BUCKET_ML) },
        kcalLeftBucket = facts.kcalLeft?.let { Math.floorDiv(it, KCAL_BUCKET) },
        stepsBucket = facts.steps?.let { Math.floorDiv(it, STEPS_BUCKET) },
        mealsLogged = facts.mealsLogged,
        indoorOnly = facts.indoorOnly,
        outdoorWarning = facts.outdoorWarning,
        eventKind = facts.eventKind,
    )

    /**
     * Keeps the stored nudge (and any server wording on it) while the moment, user, validity window and coarse
     * material facts bucket are unchanged; only its live facts and expiry move. When the moment, user, clock window
     * or material facts bucket changes, starts a fresh LOCAL nudge with a new fingerprint so AI can re-upgrade.
     */
    fun reduce(
        existing: CoachNudge?,
        pick: CoachMomentPick,
        userId: String,
        nowMs: Long,
        localText: (CoachMoment, CoachFacts) -> LocalText,
    ): Reduction {
        if (existing != null &&
            existing.ownerUserId == userId &&
            existing.moment == pick.moment &&
            nowMs in existing.selectedAtMs..existing.validUntilMs &&
            materialFactsBucket(existing.facts) == materialFactsBucket(pick.facts)
        ) {
            return Reduction(
                existing.copy(facts = pick.facts, validUntilMs = pick.validUntilMs, computedAtMs = nowMs),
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
