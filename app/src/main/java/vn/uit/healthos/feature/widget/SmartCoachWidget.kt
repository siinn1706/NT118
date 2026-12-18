package vn.uit.healthos.feature.widget

import android.content.Context
import androidx.annotation.DrawableRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.provideContent
import androidx.glance.color.ColorProvider
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import vn.uit.healthos.R
import vn.uit.healthos.feature.coach.CoachAction
import vn.uit.healthos.feature.coach.CoachMoment
import vn.uit.healthos.feature.coach.CoachNudge
import vn.uit.healthos.feature.coach.CoachSource
import vn.uit.healthos.feature.coach.EventKind
import vn.uit.healthos.feature.home.TodayMetrics
import vn.uit.healthos.feature.meds.DoseCacheEntity
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** What the coach widget draws, once the privacy gate has let the data through. */
internal data class CoachWidgetState(
    val nudge: CoachNudge?,
    val metrics: TodayMetrics,
    val nextDose: DoseCacheEntity?,
    val nowMs: Long,
)

/** Which family of moments a nudge belongs to; it picks the accent colour and the icon. */
internal enum class CoachTheme(@param:DrawableRes val icon: Int) {
    WATER(R.drawable.widget_ic_water),
    MEAL(R.drawable.widget_ic_meal),
    SLEEP(R.drawable.widget_ic_moon),
    MOVE(R.drawable.widget_ic_walk),
    GENERAL(R.drawable.widget_ic_sparkle),
}

internal object SmartCoachModel {
    fun themeOf(moment: CoachMoment): CoachTheme = when (moment) {
        CoachMoment.HEAT_HYDRATION, CoachMoment.HYDRATION_GAP -> CoachTheme.WATER
        CoachMoment.PRE_EVENT_FUEL, CoachMoment.MEAL_BREAKFAST, CoachMoment.MEAL_LUNCH, CoachMoment.MEAL_DINNER ->
            CoachTheme.MEAL
        CoachMoment.BEDTIME_WINDDOWN -> CoachTheme.SLEEP
        CoachMoment.MOVE_NUDGE -> CoachTheme.MOVE
        CoachMoment.MORNING_BRIEF, CoachMoment.DAY_RECAP, CoachMoment.STEADY -> CoachTheme.GENERAL
    }

    /**
     * A nudge past its expiry (the alarm that renews it came late) must not keep telling the user about a moment that
     * has gone, so the widget falls back to a neutral progress line instead.
     */
    fun isFresh(nudge: CoachNudge?, nowMs: Long): Boolean = nudge != null && nowMs <= nudge.validUntilMs

    /** When the upcoming event starts, from the minutes the facts held when they were read. */
    fun eventStartMs(nudge: CoachNudge): Long? =
        nudge.facts.eventStartsInMin?.let { nudge.computedAtMs + it * 60_000L }

    fun showsEvent(nudge: CoachNudge, nowMs: Long): Boolean {
        val start = eventStartMs(nudge) ?: return false
        return nudge.facts.eventKind != null && start >= nowMs
    }
}

/**
 * The coach's current sentence with one-tap action and today's progress rings. Three sizes: 2x2 (sentence and
 * button), 4x2 (adds the rings) and 4x3 (adds the next event and dose). Gated like every widget: nothing is shown
 * while signed out or locked.
 */
class SmartCoachWidget : GlanceAppWidget() {

    override val sizeMode: SizeMode = SizeMode.Responsive(setOf(COMPACT, WIDE, TALL))

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val state = observeState(widgetEntryPoint(context))
        val initial = state.first()
        provideContent {
            val flow = remember { state }
            val content by flow.collectAsState(initial)
            val size = LocalSize.current
            when (val current = content) {
                is WidgetContent.Visible -> SmartCoachContent(
                    current.value,
                    wide = size.width >= WIDE.width,
                    tall = size.width >= TALL.width && size.height >= TALL.height,
                )
                else -> PrivacyNotice(current, compact = size.height < TALL.height)
            }
        }
    }

    private fun observeState(entryPoint: WidgetEntryPoint): Flow<WidgetContent<CoachWidgetState>> {
        val nowMs = System.currentTimeMillis()
        val doses = entryPoint.doseCacheDao().observeInWindow(
            startMs = nowMs - NextDoseSelector.LOOKBACK_MS,
            endMs = nowMs + NextDoseSelector.LOOKAHEAD_MS,
        )
        return combine(
            entryPoint.coachRepository().observeNudge(),
            entryPoint.todaySnapshotRepository().observeToday(),
            doses,
        ) { nudge, today, cached ->
            when (today) {
                WidgetContent.SignedOut -> WidgetContent.SignedOut
                WidgetContent.Locked -> WidgetContent.Locked
                is WidgetContent.Visible -> {
                    val now = System.currentTimeMillis()
                    val dose = NextDoseSelector.select(cached, now, ZoneId.systemDefault()).next
                    WidgetContent.Visible(CoachWidgetState(nudge, today.value, dose, now))
                }
            }
        }.distinctUntilChanged()
    }

    companion object {
        val COMPACT = DpSize(110.dp, 110.dp)
        val WIDE = DpSize(250.dp, 110.dp)
        val TALL = DpSize(250.dp, 190.dp)
    }
}

class SmartCoachWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = SmartCoachWidget()
}

private val TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

private fun formatClock(ms: Long, zone: ZoneId = ZoneId.systemDefault()): String =
    Instant.ofEpochMilli(ms).atZone(zone).toLocalTime().format(TIME_FORMAT)

private fun accentOf(theme: CoachTheme): ColorProvider = when (theme) {
    CoachTheme.WATER -> WidgetColors.accent
    CoachTheme.MEAL -> ColorProvider(day = Color(0xFFB4442F), night = Color(0xFFFDA48F))
    CoachTheme.SLEEP -> ColorProvider(day = Color(0xFF5B4BC4), night = Color(0xFFC4B5FD))
    CoachTheme.MOVE -> ColorProvider(day = Color(0xFF15803D), night = Color(0xFF86EFAC))
    CoachTheme.GENERAL -> WidgetColors.accent
}

@Composable
private fun SmartCoachContent(state: CoachWidgetState, wide: Boolean, tall: Boolean) {
    val context = LocalContext.current
    val nudge = state.nudge?.takeIf { SmartCoachModel.isFresh(it, state.nowMs) }
    val theme = nudge?.let { SmartCoachModel.themeOf(it.moment) } ?: CoachTheme.GENERAL
    val accent = accentOf(theme)
    val title = nudge?.title ?: context.getString(R.string.widget_coach_neutral_title)
    val body = nudge?.body ?: context.getString(
        R.string.widget_coach_neutral_body,
        formatCount(state.metrics.stepsToday),
        formatCount(state.metrics.hydrationMl),
    )
    val open = if (nudge?.action == CoachAction.SLEEP_HYGIENE || nudge?.moment == CoachMoment.BEDTIME_WINDDOWN) {
        openAppAction(WidgetIntents.Destination.BREATHING)
    } else {
        openAppAction(WidgetIntents.Destination.COACH)
    }

    GlassPanel(onClick = open, padding = 10.dp) {
        Column(modifier = GlanceModifier.fillMaxWidth()) {
            if (!wide) {
                CompactBody(theme, accent, title, nudge, state)
            } else {
                Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                    Column(modifier = GlanceModifier.defaultWeight()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            WidgetIcon(theme.icon, accent, size = 18.dp)
                            Spacer(GlanceModifier.width(6.dp))
                            TitleText(title, maxLines = 1)
                        }
                        Spacer(GlanceModifier.height(3.dp))
                        CaptionText(body, maxLines = 3)
                        Spacer(GlanceModifier.height(6.dp))
                        ActionRow(nudge, showRefresh = true)
                    }
                    Spacer(GlanceModifier.width(8.dp))
                    Rings(state.metrics)
                }
                if (tall) {
                    Spacer(GlanceModifier.height(8.dp))
                    DetailRow(nudge, state)
                }
            }
        }
    }
}

@Composable
private fun CompactBody(theme: CoachTheme, accent: ColorProvider, title: String, nudge: CoachNudge?, state: CoachWidgetState) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        WidgetIcon(theme.icon, accent, size = 20.dp)
        Spacer(GlanceModifier.width(6.dp))
        TitleText(title, maxLines = 3)
    }
    Spacer(GlanceModifier.height(8.dp))
    ActionRow(nudge, showRefresh = false)
}

@Composable
private fun TitleText(text: String, maxLines: Int) {
    Text(
        text = text,
        style = TextStyle(color = WidgetColors.onPanel, fontSize = 14.sp, fontWeight = FontWeight.Bold),
        maxLines = maxLines,
    )
}

@Composable
private fun ActionRow(nudge: CoachNudge?, showRefresh: Boolean) {
    val context = LocalContext.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        val (label, onClick) = actionFor(nudge)
        PillButton(text = label, onClick = onClick, style = PillStyle.ACCENT)
        if (showRefresh) {
            Spacer(GlanceModifier.width(6.dp))
            PillButton(
                text = "",
                onClick = actionRunCallback<RefreshCoachAction>(),
                style = PillStyle.CHIP,
                icon = R.drawable.widget_ic_sync,
                contentDescription = context.getString(R.string.widget_coach_refresh_cd),
            )
        }
    }
}

/** The button label and what it does, by the nudge's action; a missing nudge just opens the app. */
@Composable
private fun actionFor(nudge: CoachNudge?): Pair<String, Action> {
    val context = LocalContext.current
    return when {
        nudge?.action == CoachAction.LOG_WATER ->
            context.getString(R.string.widget_coach_action_water) to actionRunCallback<AddWaterAction>()
        nudge?.action == CoachAction.LOG_MEAL ->
            context.getString(R.string.widget_coach_action_meal) to openAppAction(WidgetIntents.Destination.MEAL_SNAP)
        nudge?.action == CoachAction.SLEEP_HYGIENE || nudge?.moment == CoachMoment.BEDTIME_WINDDOWN ->
            context.getString(R.string.widget_coach_action_breathing) to openAppAction(WidgetIntents.Destination.BREATHING)
        nudge?.action == CoachAction.OPEN_CHAT ->
            context.getString(R.string.widget_coach_action_chat) to openAppAction(
                WidgetIntents.Destination.CHAT,
                prompt = context.getString(R.string.widget_coach_chat_prompt, nudge.title),
            )
        else ->
            context.getString(R.string.widget_coach_action_open) to openAppAction(WidgetIntents.Destination.COACH)
    }
}

@Composable
private fun Rings(metrics: TodayMetrics) {
    val context = LocalContext.current
    val steps = progressOf(metrics.stepsToday.toDouble(), metrics.stepGoal.toDouble())
    val water = progressOf(metrics.hydrationMl.toDouble(), metrics.hydrationTargetMl.toDouble())
    val kcal = progressOf(metrics.caloriesIn ?: 0.0, (metrics.calorieTarget ?: 0).toDouble())
    Row(verticalAlignment = Alignment.CenterVertically) {
        MiniRing(
            steps, WidgetColors.RING_GOOD, R.drawable.widget_ic_walk,
            context.getString(R.string.widget_coach_ring_steps_cd, percent(steps)),
        )
        Spacer(GlanceModifier.width(4.dp))
        MiniRing(
            water, WidgetColors.RING_WATER, R.drawable.widget_ic_water,
            context.getString(R.string.widget_coach_ring_water_cd, percent(water)),
        )
        Spacer(GlanceModifier.width(4.dp))
        MiniRing(
            kcal, WidgetColors.RING_ENERGY, R.drawable.widget_ic_flame,
            context.getString(R.string.widget_coach_ring_kcal_cd, percent(kcal)),
        )
    }
}

private fun percent(progress: Float): Int = (progress * 100).toInt()

@Composable
private fun MiniRing(progress: Float, ringColor: Int, @DrawableRes icon: Int, description: String) {
    ProgressRing(progress = progress, ringColor = ringColor, size = 32.dp, contentDescription = description) {
        WidgetIcon(icon, WidgetColors.onPanelMuted, size = 12.dp)
    }
}

/** Next event and next dose chips plus where the wording came from, shown only on the tallest size. */
@Composable
private fun DetailRow(nudge: CoachNudge?, state: CoachWidgetState) {
    val context = LocalContext.current
    Column(modifier = GlanceModifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (nudge != null && SmartCoachModel.showsEvent(nudge, state.nowMs)) {
                val start = SmartCoachModel.eventStartMs(nudge) ?: 0L
                PillButton(
                    text = context.getString(
                        R.string.widget_coach_event_chip,
                        context.getString(kindLabel(nudge.facts.eventKind)),
                        formatClock(start),
                    ),
                    onClick = openAppAction(WidgetIntents.Destination.HOME),
                    style = PillStyle.CHIP,
                )
                Spacer(GlanceModifier.width(6.dp))
            }
            state.nextDose?.let { dose ->
                PillButton(
                    text = context.getString(
                        R.string.widget_coach_dose_chip,
                        formatClock(NextDoseSelector.dueAtMs(dose), ZoneId.systemDefault()),
                    ),
                    onClick = openAppAction(WidgetIntents.Destination.MEDS),
                    style = PillStyle.CHIP,
                )
            }
        }
        nudge?.let {
            Spacer(GlanceModifier.height(6.dp))
            CaptionText(context.getString(sourceLabel(it.source)))
        }
    }
}

private fun kindLabel(kind: EventKind?): Int = when (kind) {
    EventKind.CLASS -> R.string.widget_coach_kind_class
    EventKind.EXAM -> R.string.widget_coach_kind_exam
    EventKind.WORKOUT -> R.string.widget_coach_kind_workout
    EventKind.MEETING -> R.string.widget_coach_kind_meeting
    EventKind.OTHER, null -> R.string.widget_coach_kind_other
}

private fun sourceLabel(source: CoachSource): Int = when (source) {
    CoachSource.LOCAL -> R.string.widget_coach_source_local
    CoachSource.RULE -> R.string.widget_coach_source_rule
    CoachSource.AI -> R.string.widget_coach_source_ai
}
