package vn.uit.healthos.feature.coach

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import vn.uit.healthos.R
import vn.uit.healthos.core.designsystem.theme.HealthOsTheme

/**
 * Health Connect opens this screen from its permission dialog to explain why the app reads sleep sessions. It is a
 * plain statement: sleep times stay on the phone and only set the coach's bedtime and wake-up window.
 */
class SleepPermissionRationaleActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            HealthOsTheme {
                Column(modifier = Modifier.fillMaxSize().padding(24.dp)) {
                    Text(
                        text = stringResource(R.string.coach_sleep_rationale_title),
                        style = MaterialTheme.typography.titleLarge,
                    )
                    Text(
                        text = stringResource(R.string.coach_sleep_rationale_body),
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                }
            }
        }
    }
}
