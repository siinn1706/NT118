package vn.uit.healthos.feature.coach

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.DirectionsWalk
import androidx.compose.material.icons.rounded.Air
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Restaurant
import androidx.compose.material.icons.rounded.WaterDrop
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import vn.uit.healthos.R
import vn.uit.healthos.core.designsystem.component.BentoCard
import vn.uit.healthos.core.designsystem.component.PlainButton
import vn.uit.healthos.core.designsystem.component.PrimaryButton
import vn.uit.healthos.core.designsystem.component.SecondaryButton
import vn.uit.healthos.feature.coach.breathing.BreathingMode
import vn.uit.healthos.feature.widget.CoachTheme
import vn.uit.healthos.feature.widget.SmartCoachModel
import vn.uit.healthos.feature.widget.WidgetIntents
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

/**
 * The coach's sentence on Home, with the same one-tap action as the widget, a "why" line and a way to ask the AI
 * doctor about it. It lives inside the app lock, so it shows the full text.
 */
@Composable
fun CoachCard(
    nudge: CoachNudge,
    onAddWater: () -> Unit,
    onOpenSnap: () -> Unit,
    onOpenChat: (String?) -> Unit,
    modifier: Modifier = Modifier,
    onStartBreathing: (BreathingMode) -> Unit = {},
    viewModel: CoachViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) {
        viewModel.onOpened()
        viewModel.refreshPermissions()
    }
    val calendar = rememberCalendarPermissionRequest(viewModel::onCalendarPermissionResult)
    val prompt = stringResource(R.string.coach_chat_prompt, nudge.body).take(WidgetIntents.MAX_PROMPT_LENGTH)

    BentoCard(
        containerColor = MaterialTheme.colorScheme.primaryContainer,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(iconFor(nudge.moment), contentDescription = null, modifier = Modifier.size(20.dp))
            Text(
                text = nudge.title,
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.weight(1f),
            )
            if (nudge.source == CoachSource.AI) {
                Text(
                    text = stringResource(R.string.coach_source_ai),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(nudge.body, style = MaterialTheme.typography.bodyMedium)

        val why = CoachWhy.of(nudge)
        if (why.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                why.forEach { part ->
                    Text(
                        text = whyText(part),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        if (nudge.source == CoachSource.AI && nudge.disclaimer.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = nudge.disclaimer,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
            )
        }

        Spacer(Modifier.height(10.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            when (nudge.action) {
                CoachAction.LOG_WATER -> PrimaryButton(
                    text = stringResource(R.string.coach_action_water),
                    onClick = onAddWater,
                    leadingIcon = Icons.Rounded.WaterDrop,
                )
                CoachAction.LOG_MEAL -> PrimaryButton(
                    text = stringResource(R.string.coach_action_meal),
                    onClick = onOpenSnap,
                    leadingIcon = Icons.Rounded.Restaurant,
                )
                CoachAction.SLEEP_HYGIENE -> PrimaryButton(
                    text = stringResource(R.string.coach_action_breathing),
                    onClick = { onStartBreathing(BreathingMode.CALM_478) },
                    leadingIcon = Icons.Rounded.Air,
                )
                else -> Unit
            }
            SecondaryButton(text = stringResource(R.string.coach_ask_more), onClick = { onOpenChat(prompt) })
        }

        if (state.showCalendarHint) {
            Spacer(Modifier.height(12.dp))
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.coach_calendar_hint_title), style = MaterialTheme.typography.titleSmall)
                Text(
                    text = stringResource(R.string.coach_calendar_hint_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    PlainButton(
                        text = stringResource(R.string.coach_calendar_hint_enable),
                        onClick = { if (calendar.permanentlyDenied) calendar.openAppSettings() else calendar.request() },
                    )
                    PlainButton(
                        text = stringResource(R.string.coach_calendar_hint_later),
                        onClick = viewModel::dismissCalendarHint,
                    )
                }
            }
        }
    }
}

private fun iconFor(moment: CoachMoment) = when (SmartCoachModel.themeOf(moment)) {
    CoachTheme.WATER -> Icons.Rounded.WaterDrop
    CoachTheme.MEAL -> Icons.Rounded.Restaurant
    CoachTheme.SLEEP -> Icons.Rounded.Bedtime
    CoachTheme.MOVE -> Icons.AutoMirrored.Rounded.DirectionsWalk
    CoachTheme.GENERAL -> Icons.Rounded.AutoAwesome
}

@Composable
private fun whyText(part: WhyPart): String = when (part) {
    is WhyPart.Temperature -> stringResource(R.string.coach_why_temp, part.celsius)
    is WhyPart.WaterGap -> stringResource(R.string.coach_why_gap, formatHours(part.minutes))
    is WhyPart.Event -> stringResource(
        R.string.coach_why_event,
        stringResource(eventLabel(part.kind)),
        Instant.ofEpochMilli(part.startMs).atZone(ZoneId.systemDefault()).toLocalTime().format(CLOCK),
    )
    is WhyPart.KcalLeft -> stringResource(R.string.coach_why_kcal, "%,d".format(Locale.forLanguageTag("vi"), part.kcal))
    is WhyPart.Steps -> stringResource(
        R.string.coach_why_steps,
        "%,d".format(Locale.forLanguageTag("vi"), part.steps),
        "%,d".format(Locale.forLanguageTag("vi"), part.goal),
    )
}

/** Minutes as hours with one decimal and a comma, e.g. 150 -> "2,5". */
internal fun formatHours(minutes: Int): String =
    "%.1f".format(Locale.forLanguageTag("vi"), minutes / 60.0)

private fun eventLabel(kind: EventKind): Int = when (kind) {
    EventKind.CLASS -> R.string.widget_coach_kind_class
    EventKind.EXAM -> R.string.widget_coach_kind_exam
    EventKind.WORKOUT -> R.string.widget_coach_kind_workout
    EventKind.MEETING -> R.string.widget_coach_kind_meeting
    EventKind.OTHER -> R.string.widget_coach_kind_other
}
