package vn.uit.healthos.feature.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.provideContent
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.width
import vn.uit.healthos.R
import vn.uit.healthos.feature.home.TodayMetrics

/** Today's steps (2x1 bar, 2x2 ring) with a small action that queues the day's total for sync. */
class StepsWidget : GlanceAppWidget() {

    override val sizeMode: SizeMode = SizeMode.Responsive(setOf(BAR, SYNC_BAR, WIDE_BAR, SQUARE, SQUARE_SYNC, SQUARE_HINT, LARGE))

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val entryPoint = widgetEntryPoint(context)
        val repository = entryPoint.todaySnapshotRepository()
        val coach = entryPoint.coachRepository()
        val initial = repository.today()
        val initialNudge = coach.currentNudge()
        provideContent {
            val flow = remember { repository.observeToday() }
            val content by flow.collectAsState(initial)
            val nudge by remember { coach.observeNudge() }.collectAsState(initialNudge)
            val tall = LocalSize.current.height >= SQUARE.height
            val withHint = LocalSize.current.height >= SQUARE_HINT.height
            when (val current = content) {
                is WidgetContent.Visible -> {
                    val hint = if (withHint) {
                        WidgetHint.forKind(WidgetKind.STEPS, nudge, current.value, System.currentTimeMillis())
                    } else {
                        null
                    }
                    StepsContent(current.value, tall, hint)
                }
                else -> PrivacyNotice(current, compact = !tall)
            }
        }
    }

    companion object {
        val BAR = DpSize(110.dp, 40.dp)
        val SYNC_BAR = DpSize(150.dp, 40.dp)
        val WIDE_BAR = DpSize(200.dp, 40.dp)
        val SQUARE = DpSize(110.dp, 110.dp)
        val SQUARE_SYNC = DpSize(144.dp, 110.dp)
        val SQUARE_HINT = DpSize(144.dp, 160.dp)
        val LARGE = DpSize(144.dp, 200.dp)
    }
}

class StepsWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = StepsWidget()
}

@Composable
private fun StepsContent(metrics: TodayMetrics, tall: Boolean, hint: WidgetHint.Hint?) {
    val context = LocalContext.current
    val progress = progressOf(metrics.stepsToday.toDouble(), metrics.stepGoal.toDouble())
    val goal = context.getString(R.string.widget_steps_goal, formatCount(metrics.stepGoal))
    val sync = actionRunCallback<SyncStepsAction>()
    val syncDescription = context.getString(R.string.widget_steps_sync_cd)
    val size = LocalSize.current

    GlassPanel(
        onClick = openAppAction(WidgetIntents.Destination.HOME),
        padding = if (tall) 12.dp else 10.dp,
        verticalPadding = if (tall) 10.dp else 6.dp,
        contentAlignment = if (tall) Alignment.TopStart else Alignment.CenterStart,
    ) {
        if (tall) {
            Column(modifier = GlanceModifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                WidgetHeader(R.drawable.widget_ic_walk, context.getString(R.string.widget_steps_name))
                Spacer(GlanceModifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ProgressRing(
                        progress = progress,
                        ringColor = WidgetColors.RING_GOOD,
                        size = 64.dp,
                        contentDescription = null,
                    ) {
                        ValueText(formatCount(metrics.stepsToday), fontSize = 13.sp)
                        CaptionText(context.getString(R.string.widget_steps_unit))
                    }
                    if (size.width >= StepsWidget.SQUARE_SYNC.width) {
                        Spacer(GlanceModifier.width(8.dp))
                        PillButton(
                            text = "",
                            onClick = sync,
                            style = PillStyle.CHIP,
                            icon = R.drawable.widget_ic_sync,
                            contentDescription = syncDescription,
                        )
                    }
                }
                // The hint says how much is left, so it replaces the goal where both would not fit.
                if (hint == null || size.height >= StepsWidget.LARGE.height) {
                    Spacer(GlanceModifier.height(4.dp))
                    CaptionText(goal)
                }
                if (hint != null) {
                    Spacer(GlanceModifier.height(4.dp))
                    HintLine(hint, maxLines = if (size.height >= StepsWidget.LARGE.height) 3 else 2)
                }
            }
        } else {
            Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                val wide = size.width >= StepsWidget.WIDE_BAR.width
                Column(modifier = GlanceModifier.defaultWeight()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        WidgetIcon(R.drawable.widget_ic_walk, WidgetColors.accent, size = 16.dp)
                        Spacer(GlanceModifier.width(4.dp))
                        ValueText(formatCount(metrics.stepsToday), fontSize = if (wide) 18.sp else 14.sp)
                        if (wide) {
                            Spacer(GlanceModifier.width(4.dp))
                            CaptionText(context.getString(R.string.widget_steps_unit))
                        }
                    }
                    Spacer(GlanceModifier.height(4.dp))
                    ProgressBar(progress)
                }
                // Without room for both, the count wins over the button.
                if (size.width >= StepsWidget.SYNC_BAR.width) {
                    Spacer(GlanceModifier.width(8.dp))
                    PillButton(
                        text = "",
                        onClick = sync,
                        style = PillStyle.CHIP,
                        icon = R.drawable.widget_ic_sync,
                        contentDescription = syncDescription,
                    )
                }
            }
        }
    }
}
