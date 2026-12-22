package vn.uit.healthos.feature.profile

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import vn.uit.healthos.R
import vn.uit.healthos.core.designsystem.component.BentoCard
import vn.uit.healthos.core.designsystem.component.DetailScaffold
import vn.uit.healthos.core.designsystem.component.ErrorState
import vn.uit.healthos.core.designsystem.component.GlassBanner
import vn.uit.healthos.core.designsystem.component.GlassBannerTone
import vn.uit.healthos.core.designsystem.component.GlassTextField
import vn.uit.healthos.core.designsystem.component.LoadingState
import vn.uit.healthos.core.designsystem.component.PrimaryButton
import vn.uit.healthos.core.designsystem.component.SectionHeader
import vn.uit.healthos.core.ui.asString

/** Weight, height, target weight and the daily step and water goals, editable after onboarding. */
@Composable
fun BodyGoalsScreen(
    state: BodyGoalsUiState,
    onUpdate: ((BodyGoalsForm) -> BodyGoalsForm) -> Unit,
    onSave: () -> Unit,
    onRetryLoad: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    DetailScaffold(
        title = stringResource(R.string.body_goals_title),
        onBack = onBack,
        modifier = modifier,
    ) { padding ->
        val contentModifier = Modifier.fillMaxSize().padding(padding)
        when {
            !state.loaded && state.loadError != null ->
                ErrorState(message = state.loadError.asString(), onRetry = onRetryLoad, modifier = contentModifier)
            !state.loaded -> LoadingState(modifier = contentModifier)
            else -> Column(
                modifier = Modifier
                    .fillMaxSize()
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(padding)
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                val form = state.form
                SectionHeader(title = stringResource(R.string.body_goals_body_section))
                BentoCard(modifier = Modifier.fillMaxWidth()) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        NumberField(form.weightKg, R.string.body_goals_weight, decimal = true, enabled = !state.saving) { v ->
                            onUpdate { it.copy(weightKg = v) }
                        }
                        NumberField(form.heightCm, R.string.body_goals_height, decimal = true, enabled = !state.saving) { v ->
                            onUpdate { it.copy(heightCm = v) }
                        }
                        NumberField(
                            form.targetWeightKg,
                            R.string.body_goals_target_weight,
                            decimal = true,
                            enabled = !state.saving,
                        ) { v -> onUpdate { it.copy(targetWeightKg = v) } }
                    }
                }

                SectionHeader(title = stringResource(R.string.body_goals_daily_section))
                BentoCard(modifier = Modifier.fillMaxWidth()) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        NumberField(form.stepGoal, R.string.body_goals_steps, decimal = false, enabled = !state.saving) { v ->
                            onUpdate { it.copy(stepGoal = v) }
                        }
                        NumberField(form.waterGoalMl, R.string.body_goals_water, decimal = false, enabled = !state.saving) { v ->
                            onUpdate { it.copy(waterGoalMl = v) }
                        }
                        Text(
                            text = stringResource(R.string.body_goals_default_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                state.saveError?.let { err ->
                    GlassBanner(message = err.asString(), tone = GlassBannerTone.Error, modifier = Modifier.fillMaxWidth())
                }

                PrimaryButton(
                    text = stringResource(R.string.action_save),
                    onClick = onSave,
                    loading = state.saving,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun NumberField(
    value: String,
    labelRes: Int,
    decimal: Boolean,
    enabled: Boolean,
    onChange: (String) -> Unit,
) {
    GlassTextField(
        value = value,
        onValueChange = { raw -> onChange(raw.filter { it.isDigit() || (decimal && (it == '.' || it == ',')) }) },
        label = stringResource(labelRes),
        enabled = enabled,
        keyboardOptions = KeyboardOptions(keyboardType = if (decimal) KeyboardType.Decimal else KeyboardType.Number),
        modifier = Modifier.fillMaxWidth(),
    )
}
