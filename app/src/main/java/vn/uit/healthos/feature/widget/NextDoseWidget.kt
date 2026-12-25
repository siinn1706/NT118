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
import androidx.glance.action.actionParametersOf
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
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import vn.uit.healthos.R
import vn.uit.healthos.feature.meds.DoseCacheEntity

/** Next open dose with Taken / Snooze 10' actions (3x1); at 3x2 it also lists the doses left today. */
class NextDoseWidget : GlanceAppWidget() {

    override val sizeMode: SizeMode = SizeMode.Responsive(setOf(ROW, SNOOZE_ROW, WIDE_ROW, LIST, SNOOZE_LIST, WIDE_LIST))

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val entryPoint = widgetEntryPoint(context)
        val agenda = observeAgenda(entryPoint)
        val initial = agenda.first()
        provideContent {
            val flow = remember { agenda }
            val content by flow.collectAsState(initial)
            val list = LocalSize.current.height >= LIST.height
            when (val current = content) {
                is WidgetContent.Visible -> NextDoseContent(current.value, list)
                else -> PrivacyNotice(current, compact = !list)
            }
        }
    }

    private fun observeAgenda(entryPoint: WidgetEntryPoint): Flow<WidgetContent<DoseAgenda>> {
        val nowMs = System.currentTimeMillis()
        val doses = entryPoint.doseCacheDao().observeInWindow(
            // Wider than the grace period: a dose scheduled long ago can be snoozed until now.
            startMs = nowMs - NextDoseSelector.LOOKBACK_MS,
            endMs = nowMs + NextDoseSelector.LOOKAHEAD_MS,
        )
        return combine(entryPoint.todaySnapshotRepository().observeAccess(), doses) { access, cached ->
            WidgetPrivacy.gate(access) {
                NextDoseSelector.select(cached, System.currentTimeMillis(), ZoneId.systemDefault())
            }
        }.distinctUntilChanged()
    }

    companion object {
        val ROW = DpSize(180.dp, 40.dp)
        val SNOOZE_ROW = DpSize(220.dp, 40.dp)
        val WIDE_ROW = DpSize(300.dp, 40.dp)
        val LIST = DpSize(180.dp, 110.dp)
        val SNOOZE_LIST = DpSize(220.dp, 110.dp)
        val WIDE_LIST = DpSize(300.dp, 110.dp)
    }
}

class NextDoseWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = NextDoseWidget()
}

private val TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

private fun formatTime(ms: Long): String =
    Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalTime().format(TIME_FORMAT)

@Composable
private fun NextDoseContent(agenda: DoseAgenda, list: Boolean) {
    val context = LocalContext.current
    val fallbackName = context.getString(R.string.nav_meds)
    GlassPanel(
        onClick = openAppAction(WidgetIntents.Destination.MEDS),
        padding = 10.dp,
        verticalPadding = if (list) 10.dp else 6.dp,
        contentAlignment = if (list) Alignment.TopStart else Alignment.CenterStart,
    ) {
        Column(modifier = GlanceModifier.fillMaxWidth()) {
            if (list) {
                WidgetHeader(R.drawable.widget_ic_pill, context.getString(R.string.widget_dose_title))
                Spacer(GlanceModifier.height(6.dp))
            }
            val next = agenda.next
            if (next == null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (!list) {
                        WidgetIcon(R.drawable.widget_ic_pill, WidgetColors.accent, size = 18.dp)
                        Spacer(GlanceModifier.width(6.dp))
                    }
                    CaptionText(context.getString(R.string.widget_dose_none), maxLines = 2)
                }
            } else {
                NextDoseRow(next, fallbackName)
            }
            if (list && agenda.laterToday.isNotEmpty()) {
                Spacer(GlanceModifier.height(8.dp))
                Column(modifier = GlanceModifier.fillMaxWidth()) {
                    CaptionText(context.getString(R.string.widget_dose_later))
                    agenda.laterToday.forEach { dose ->
                        Spacer(GlanceModifier.height(2.dp))
                        LaterDoseRow(dose, fallbackName)
                    }
                }
            }
        }
    }
}

/**
 * Name, strength and time are separate texts, so a long name is shortened without cutting "500 mg" to "50…".
 * Nobody should tick off a dose unseen, so a narrow widget gives up the button labels, then the snooze button.
 */
@Composable
private fun NextDoseRow(dose: DoseCacheEntity, fallbackName: String) {
    val context = LocalContext.current
    val name = dose.planName.ifBlank { fallbackName }
    val strength = dose.strength.orEmpty()
    val title = "$name $strength".trim()
    val due = formatTime(NextDoseSelector.dueAtMs(dose))
    val snoozed = dose.snoozedUntilMs != null
    val whenText = context.getString(if (snoozed) R.string.widget_dose_snoozed_until else R.string.widget_dose_at, due)
    val labelled = LocalSize.current.width >= NextDoseWidget.WIDE_ROW.width
    val params = actionParametersOf(DoseWidgetActions.OCCURRENCE_ID to dose.occurrenceId)
    Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(
            modifier = GlanceModifier.defaultWeight().semantics { contentDescription = "$title, $whenText" },
        ) {
            ValueText(name, fontSize = 14.sp)
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (strength.isNotBlank()) {
                    CaptionText(strength, color = WidgetColors.onPanel)
                    Spacer(GlanceModifier.width(6.dp))
                }
                if (snoozed) {
                    WidgetIcon(R.drawable.widget_ic_snooze, WidgetColors.onPanelMuted, size = 12.dp)
                    Spacer(GlanceModifier.width(2.dp))
                }
                CaptionText(due)
            }
        }
        Spacer(GlanceModifier.width(6.dp))
        PillButton(
            text = if (labelled) context.getString(R.string.widget_dose_taken) else "",
            onClick = actionRunCallback<DoseTakenAction>(params),
            style = PillStyle.ACCENT,
            icon = if (labelled) null else R.drawable.widget_ic_check,
            contentDescription = context.getString(R.string.widget_dose_taken_cd, title),
        )
        if (LocalSize.current.width >= NextDoseWidget.SNOOZE_ROW.width) {
            Spacer(GlanceModifier.width(4.dp))
            PillButton(
                text = "",
                onClick = actionRunCallback<DoseSnoozeAction>(params),
                style = PillStyle.CHIP,
                icon = R.drawable.widget_ic_snooze,
                contentDescription = context.getString(R.string.widget_dose_snooze_cd, title),
            )
        }
    }
}

@Composable
private fun LaterDoseRow(dose: DoseCacheEntity, fallbackName: String) {
    Row(modifier = GlanceModifier.fillMaxWidth()) {
        CaptionText(formatTime(NextDoseSelector.dueAtMs(dose)))
        Spacer(GlanceModifier.width(6.dp))
        Column(modifier = GlanceModifier.defaultWeight()) {
            CaptionText(dose.planName.ifBlank { fallbackName }, color = WidgetColors.onPanel)
        }
        dose.strength?.ifBlank { null }?.let {
            Spacer(GlanceModifier.width(6.dp))
            CaptionText(it, color = WidgetColors.onPanel)
        }
    }
}
