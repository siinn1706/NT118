package vn.uit.healthos.feature.coach

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dagger.hilt.android.AndroidEntryPoint
import vn.uit.healthos.R
import vn.uit.healthos.core.data.session.AppPreferences
import vn.uit.healthos.core.data.session.AppPreferencesRepository
import vn.uit.healthos.core.designsystem.component.BentoCard
import vn.uit.healthos.core.designsystem.component.DetailScaffold
import vn.uit.healthos.core.designsystem.glass.GlassRoot
import vn.uit.healthos.core.designsystem.theme.HealthOsTheme
import javax.inject.Inject

/**
 * Health Connect opens this screen from its permission dialog and system Settings to explain why HealthOS requests
 * its 5 foreground-only permissions (sleep read, steps read, heart rate read/write, hydration write).
 */
@AndroidEntryPoint
class SleepPermissionRationaleActivity : ComponentActivity() {

    @Inject
    lateinit var preferencesRepository: AppPreferencesRepository

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val prefs by preferencesRepository.preferences.collectAsStateWithLifecycle(initialValue = AppPreferences())
            HealthOsTheme(
                themeMode = prefs.themeMode,
                dynamicColor = prefs.dynamicColor,
                accentPreset = prefs.accentPreset,
                backgroundStyle = prefs.backgroundStyle,
                reducedTransparency = prefs.reducedTransparency,
            ) {
                GlassRoot(modifier = Modifier.fillMaxSize()) {
                    DetailScaffold(
                        title = stringResource(R.string.coach_sleep_rationale_title),
                        onBack = ::finish,
                    ) { padding ->
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .padding(padding)
                                .padding(horizontal = 20.dp, vertical = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            BentoCard(modifier = Modifier.fillMaxWidth()) {
                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Text(
                                        text = stringResource(R.string.coach_sleep_rationale_title),
                                        style = MaterialTheme.typography.titleMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Text(
                                        text = stringResource(R.string.coach_sleep_rationale_body),
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            RationaleItemCard(
                                titleRes = R.string.hc_rationale_sleep_title,
                                bodyRes = R.string.hc_rationale_sleep_body,
                            )
                            RationaleItemCard(
                                titleRes = R.string.hc_rationale_steps_title,
                                bodyRes = R.string.hc_rationale_steps_body,
                            )
                            RationaleItemCard(
                                titleRes = R.string.hc_rationale_hr_title,
                                bodyRes = R.string.hc_rationale_hr_body,
                            )
                            RationaleItemCard(
                                titleRes = R.string.hc_rationale_hydration_title,
                                bodyRes = R.string.hc_rationale_hydration_body,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RationaleItemCard(
    @StringRes titleRes: Int,
    @StringRes bodyRes: Int,
) {
    BentoCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = stringResource(titleRes),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(bodyRes),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
