package vn.uit.healthos.feature.coach

import android.content.Context
import android.util.Log
import androidx.work.WorkManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import vn.uit.healthos.core.data.session.AppPreferencesRepository
import vn.uit.healthos.core.data.session.TokenStore
import vn.uit.healthos.core.network.ApiResult
import vn.uit.healthos.core.network.apiCall
import vn.uit.healthos.feature.meals.MealsRepository
import vn.uit.healthos.feature.profile.PreferenceSyncStore
import vn.uit.healthos.feature.widget.WidgetKind
import vn.uit.healthos.feature.widget.WidgetUpdater
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import javax.inject.Singleton

enum class AiUpgradeOutcome { DONE, RETRY }

/**
 * The single source of the coach's sentence. [recomputeLocal] needs no network and runs whenever data or the clock
 * changes; [upgradeWithAi] later swaps in the server's wording for the same moment.
 */
@Singleton
class CoachRepository @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val store: CoachStore,
    private val contextRepository: CoachContextRepository,
    private val localCopy: LocalNudgeCopy,
    private val tickScheduler: CoachTickScheduler,
    private val trigger: CoachTrigger,
    private val notifier: CoachNotifier,
    private val api: CoachApi,
    private val mealsRepository: MealsRepository,
    private val tokenStore: TokenStore,
    private val preferencesRepository: AppPreferencesRepository,
    private val syncStore: PreferenceSyncStore,
    private val widgetUpdater: WidgetUpdater,
    private val json: Json,
) {
    /** Every recompute, every write of a server reply and the sign-out wipe go through this lock. */
    private val state = CoachNudgeState(store.dataStore, tokenStore, json)

    /** The signed-in user's nudge, or null before the first computation and while signed out. */
    fun observeNudge(): Flow<CoachNudge?> = state.observe()

    suspend fun currentNudge(): CoachNudge? = observeNudge().first()

    /** Starts listening for changes. Call once from the application. */
    @OptIn(FlowPreview::class)
    fun start(scope: CoroutineScope) {
        scope.launch {
            merge(trigger.events, settingsChanges())
                .debounce(DEBOUNCE_MS)
                .collect {
                    try {
                        recomputeLocal()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "Coach recompute failed: ${e.javaClass.simpleName}")
                    }
                }
        }
        scope.launch {
            // Immediately clear any visible coach notifications as soon as App Lock is enabled.
            preferencesRepository.appLockEnabled
                .distinctUntilChanged()
                .drop(1)
                .collect { locked ->
                    if (locked) notifier.cancelAll()
                }
        }
    }

    /** Emits once at start and whenever the account, the sleep source or the calendar switch changes. */
    private fun settingsChanges(): Flow<Unit> = combine(
        preferencesRepository.preferences.map { it.usePhoneSleepSchedule to it.calendarSignalsEnabled }
            .distinctUntilChanged(),
        syncStore.accountSleepSchedule.distinctUntilChanged(),
        tokenStore.tokens.map { it?.userId }.distinctUntilChanged(),
    ) { _, _, _ -> }

    /** Resets any persisted notification timestamp that ended up in the future after a manual clock rollback. */
    suspend fun onClockChanged(nowMs: Long = System.currentTimeMillis()) {
        NotificationLogStore.resetFutureLastSent(store.dataStore, json, nowMs)
    }

    suspend fun recomputeLocal(now: ZonedDateTime = ZonedDateTime.now()) = recompute(now, askAi = true)

    /**
     * [askAi] is false only when the AI worker itself recomputes: enqueueing it again would make REPLACE cancel the
     * running worker, which goes on to upgrade the new moment anyway.
     */
    private suspend fun recompute(now: ZonedDateTime, askAi: Boolean) {
        val written = state.forSignedInUser {
            val ctx = contextRepository.current(now)
            val pick = CoachMomentSelector.select(ctx)
            val nowMs = now.toInstant().toEpochMilli()
            val reduction = CoachNudgeReducer.reduce(read(), pick, userId, nowMs, ::localText)
            // The account may have changed while the signals were read; a late write must not revive its data.
            if (!write(reduction.nudge)) return@forSignedInUser false
            tickScheduler.schedule(nextTick(ctx, pick, nowMs))
            notifier.maybeNotify(reduction.nudge, ctx.sleepWindow, now)
            if (askAi && reduction.momentChanged && CoachNudgeReducer.wantsAi(pick.moment)) {
                CoachAiWorker.enqueue(WorkManager.getInstance(context))
            }
            true
        } == true
        if (written) widgetUpdater.update(WidgetKind.COACH_DEPENDENT)
    }

    /**
     * Asks the server for wording of the current moment, at most once per selection. A reply for a moment that has
     * since moved on is dropped.
     */
    suspend fun upgradeWithAi(): AiUpgradeOutcome {
        val userId = tokenStore.current()?.userId ?: return AiUpgradeOutcome.DONE
        refreshMealsIfStale()
        val (nudge, asked) = state.forSignedInUser {
            if (this.userId == userId) read() to askedFingerprint() else null
        } ?: return AiUpgradeOutcome.DONE
        if (nudge == null || nudge.ownerUserId != userId || nudge.source != CoachSource.LOCAL) return AiUpgradeOutcome.DONE
        if (!CoachNudgeReducer.wantsAi(nudge.moment)) return AiUpgradeOutcome.DONE
        if (asked == nudge.fingerprint) return AiUpgradeOutcome.DONE
        val now = ZonedDateTime.now()
        if (now.toInstant().toEpochMilli() >= nudge.validUntilMs) return AiUpgradeOutcome.DONE

        val request = buildRequest(nudge, now)
        return when (val res = apiCall(json) { api.nudge(request).data }) {
            is ApiResult.Success -> {
                val upgraded = state.forSignedInUser {
                    if (this.userId == userId) {
                        val applied = CoachNudgeReducer.applyAi(read(), nudge.fingerprint, userId, res.data)
                            ?.let { write(it) } == true
                        markAsked(nudge.fingerprint)
                        applied
                    } else {
                        false
                    }
                } == true
                if (upgraded) widgetUpdater.update(WidgetKind.COACH_DEPENDENT)
                AiUpgradeOutcome.DONE
            }
            is ApiResult.Failure -> if (res.error.isRetryable) {
                AiUpgradeOutcome.RETRY
            } else {
                // A sign-out while the request was out must not leave this behind in the wiped store.
                state.forSignedInUser { if (this.userId == userId) markAsked(nudge.fingerprint) }
                AiUpgradeOutcome.DONE
            }
        }
    }

    /** Fetches the week of meals when the cache is empty or from before today, then recomputes with the real data. */
    private suspend fun refreshMealsIfStale() {
        if (contextRepository.current().mealsKnown) return
        if (mealsRepository.refreshWeek() is ApiResult.Success) recompute(ZonedDateTime.now(), askAi = false)
    }

    /** Wipes everything the coach keeps for the signed-in account and stops its background work. */
    suspend fun clearUserData() {
        state.clear {
            CoachAiWorker.cancel(WorkManager.getInstance(context))
            tickScheduler.cancel()
            notifier.cancelAll()
        }
    }

    private fun localText(moment: CoachMoment, facts: CoachFacts) =
        LocalText(localCopy.title(moment, facts), localCopy.body(moment, facts), localCopy.action(moment))

    /** The moment expected when the current one ends, assuming nothing else changes, so the alarm can be exact. */
    private fun nextTick(ctx: CoachContext, pick: CoachMomentPick, nowMs: Long): TickPlan {
        val at = ZonedDateTime.ofInstant(Instant.ofEpochMilli(pick.validUntilMs), ctx.now.zone)
        val elapsedMin = ((pick.validUntilMs - nowMs) / 60_000L).toInt()
        val event = ctx.nextEvent?.let { it.copy(startsInMin = it.startsInMin - elapsedMin) }
            ?.takeIf { it.startsInMin >= 0 }
        val next = CoachMomentSelector.select(ctx.copy(now = at, nextEvent = event)).moment
        return CoachTickScheduler.plan(nowMs, pick.validUntilMs, next)
    }

    private fun buildRequest(nudge: CoachNudge, now: ZonedDateTime): CoachNudgeRequestDto {
        val zone: ZoneId = now.zone
        val until = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nudge.validUntilMs), zone)
        return CoachNudgeRequestDto(
            moment = nudge.moment,
            locale = LOCALE,
            localDatetime = now.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME),
            validUntil = until.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME),
            facts = nudge.facts,
        )
    }

    private companion object {
        const val TAG = "CoachRepository"
        const val LOCALE = "vi"
        const val DEBOUNCE_MS = 300L
    }
}
