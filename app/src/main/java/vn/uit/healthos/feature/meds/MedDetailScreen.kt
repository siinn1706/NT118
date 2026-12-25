package vn.uit.healthos.feature.meds

import vn.uit.healthos.core.designsystem.motion.glassMorphAnchor
import vn.uit.healthos.core.designsystem.motion.rememberGlassMorphAnchor
import vn.uit.healthos.core.designsystem.component.ErrorState
import vn.uit.healthos.core.designsystem.component.GlassBanner
import vn.uit.healthos.core.designsystem.component.GlassBannerTone
import vn.uit.healthos.core.designsystem.component.GlassDialog
import vn.uit.healthos.core.designsystem.component.GlassTextField
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import vn.uit.healthos.R
import vn.uit.healthos.core.designsystem.component.AdaptiveColumns
import vn.uit.healthos.core.designsystem.component.BentoCard
import vn.uit.healthos.core.designsystem.component.DetailScaffold
import vn.uit.healthos.core.designsystem.component.LoadingState
import vn.uit.healthos.core.designsystem.component.PrimaryButton
import vn.uit.healthos.core.designsystem.component.SecondaryButton
import vn.uit.healthos.core.designsystem.component.SectionHeader
import vn.uit.healthos.core.designsystem.theme.LocalVitalColors
import vn.uit.healthos.core.designsystem.theme.tabular
import vn.uit.healthos.core.ui.asString

@Composable
fun MedDetailScreen(
    state: MedsUiState,
    onRetry: () -> Unit,
    onTogglePause: () -> Unit,
    onRefill: (Int) -> Unit,
    onDelete: () -> Unit,
    onEdit: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val plan = state.selectedPlan
    var showRefillDialog by rememberSaveable { mutableStateOf(false) }
    var showDeleteDialog by rememberSaveable { mutableStateOf(false) }
    val refillAnchor = rememberGlassMorphAnchor()
    val deleteAnchor = rememberGlassMorphAnchor()
    var refillUnitsText by rememberSaveable { mutableStateOf("30") }

    if (showDeleteDialog && plan != null) {
        GlassDialog(
            onDismissRequest = { showDeleteDialog = false },
            title = stringResource(R.string.meds_delete_confirm_title),
            message = stringResource(R.string.meds_delete_confirm_message, plan.name),
            confirmLabel = stringResource(R.string.action_delete),
            onConfirm = {
                showDeleteDialog = false
                onDelete()
            },
            dismissLabel = stringResource(R.string.action_cancel),
            destructive = true,
            origin = deleteAnchor,
        )
    }

    if (showRefillDialog) {
        val refillQty = refillUnitsText.toIntOrNull()?.takeIf { it in 1..MAX_SUPPLY_UNITS }
        GlassDialog(
            onDismissRequest = { showRefillDialog = false },
            title = stringResource(R.string.meds_refill_dialog_title),
            confirmLabel = stringResource(R.string.action_save),
            onConfirm = {
                if (refillQty != null) {
                    showRefillDialog = false
                    onRefill(refillQty)
                }
            },
            dismissLabel = stringResource(R.string.action_cancel),
            confirmEnabled = refillQty != null,
            origin = refillAnchor,
        ) {
            GlassTextField(
                value = refillUnitsText,
                onValueChange = { refillUnitsText = it.filter(Char::isDigit) },
                label = stringResource(R.string.meds_refill_supply_label),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }

    DetailScaffold(
        title = plan?.name ?: stringResource(R.string.nav_meds),
        onBack = onBack,
        modifier = modifier,
    ) { padding ->
        if (plan == null) {
            val err = state.detailLoadError
            if (err != null && !state.detailLoading) {
                ErrorState(
                    message = err.asString(),
                    onRetry = onRetry,
                    modifier = Modifier.padding(padding),
                )
            } else {
                LoadingState(modifier = Modifier.padding(padding))
            }
            return@DetailScaffold
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(padding)
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            state.detailLoadError?.let { err ->
                GlassBanner(
                    message = err.asString(),
                    tone = GlassBannerTone.Error,
                    actionLabel = stringResource(R.string.action_retry),
                    onAction = onRetry,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            state.detailActionError?.let { err ->
                GlassBanner(
                    message = err.asString(),
                    tone = GlassBannerTone.Error,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            BentoCard(modifier = Modifier.fillMaxWidth()) {
                Text(plan.name, style = MaterialTheme.typography.titleLarge)
                plan.strength?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                plan.instructions?.takeIf { it.isNotBlank() }?.let {
                    Spacer(Modifier.height(6.dp))
                    Text(it, style = MaterialTheme.typography.bodyMedium)
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(
                        R.string.meds_schedule_summary,
                        plan.doses.joinToString(", ") { it.time }.ifBlank { "—" },
                    ),
                    style = MaterialTheme.typography.labelLarge.tabular(),
                    color = MaterialTheme.colorScheme.primary,
                )
                plan.refillSupplyUnits?.let { units ->
                    val runsOutOn = supplyRunsOutLabel(plan.nextRefillEstimatedAt)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = if (runsOutOn != null) {
                            stringResource(R.string.meds_supply_with_date, units, runsOutOn)
                        } else {
                            stringResource(R.string.meds_supply, units)
                        },
                        style = MaterialTheme.typography.bodyMedium.tabular(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            state.selectedAdherence?.let { adh ->
                SectionHeader(title = stringResource(R.string.meds_adherence_section, adh.periodDays))
                val adherencePercent = adh.percentIfDue
                if (adherencePercent == null) {
                    BentoCard(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = stringResource(R.string.meds_adherence_none_due),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    return@let
                }
                val adherenceDescription = stringResource(
                    R.string.meds_adherence_chart_cd,
                    adh.periodDays,
                    adherencePercent,
                    adh.taken,
                    adh.skipped,
                    adh.missed,
                    adh.scheduled,
                )
                BentoCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics(mergeDescendants = true) { contentDescription = adherenceDescription },
                ) {
                    Text(
                        text = "$adherencePercent%",
                        style = MaterialTheme.typography.displaySmall.tabular(),
                        color = if (adherencePercent >= 80) LocalVitalColors.current.good else LocalVitalColors.current.watch,
                    )
                    Text(
                        text = stringResource(R.string.meds_adherence_counts, adh.taken, adh.scheduled),
                        style = MaterialTheme.typography.bodyMedium.tabular(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(12.dp))
                    AdherenceBreakdownBar(
                        taken = adh.taken,
                        skipped = adh.skipped,
                        missed = adh.missed,
                        pending = adh.pending + adh.snoozedPending,
                    )
                }
            }

            // Side by side only while both labels fit on one line; otherwise stacked at full width.
            AdaptiveColumns(modifier = Modifier.fillMaxWidth(), maxColumns = 2, horizontalSpacing = 12.dp) {
                PrimaryButton(
                    text = if (plan.status == "paused") {
                        stringResource(R.string.meds_resume_action)
                    } else {
                        stringResource(R.string.meds_pause_action)
                    },
                    onClick = onTogglePause,
                    loading = state.saving,
                )
                SecondaryButton(
                    text = stringResource(R.string.meds_refill_action),
                    onClick = { showRefillDialog = true },
                    modifier = Modifier.glassMorphAnchor(refillAnchor),
                )
            }

            SecondaryButton(
                text = stringResource(R.string.meds_edit_plan_action),
                onClick = onEdit,
                enabled = state.canEditSelectedPlan,
                modifier = Modifier.fillMaxWidth(),
            )

            SecondaryButton(
                text = stringResource(R.string.meds_delete_plan_action),
                onClick = { showDeleteDialog = true },
                destructive = true,
                enabled = !state.saving,
                modifier = Modifier
                    .fillMaxWidth()
                    .glassMorphAnchor(deleteAnchor),
            )
        }
    }
}

@Composable
private fun AdherenceBreakdownBar(
    taken: Int,
    skipped: Int,
    missed: Int,
    pending: Int,
) {
    val total = (taken + skipped + missed + pending).coerceAtLeast(1)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(14.dp)
            .clip(RoundedCornerShape(7.dp)),
    ) {
        Segment(weight = taken.toFloat() / total, color = LocalVitalColors.current.good)
        Segment(weight = skipped.toFloat() / total, color = LocalVitalColors.current.watch)
        Segment(weight = missed.toFloat() / total, color = LocalVitalColors.current.alert)
        Segment(weight = pending.toFloat() / total, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f))
    }
    Spacer(Modifier.height(8.dp))
    // One line of three counts when they fit, otherwise a grid; the counts never run into each other.
    AdaptiveColumns(modifier = Modifier.fillMaxWidth(), maxColumns = 3, horizontalSpacing = 12.dp, verticalSpacing = 4.dp) {
        Text(stringResource(R.string.meds_adherence_taken, taken), style = MaterialTheme.typography.labelSmall.tabular())
        Text(stringResource(R.string.meds_adherence_skipped, skipped), style = MaterialTheme.typography.labelSmall.tabular())
        Text(stringResource(R.string.meds_adherence_missed, missed), style = MaterialTheme.typography.labelSmall.tabular())
    }
}

@Composable
private fun RowScope.Segment(weight: Float, color: Color) {
    if (weight > 0f) {
        Box(modifier = Modifier.weight(weight).height(14.dp).background(color))
    }
}
