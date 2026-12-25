package vn.uit.healthos.feature.auth

import android.app.Activity
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.dp
import vn.uit.healthos.R
import vn.uit.healthos.core.designsystem.component.SecondaryButton

/** "or" divider and the Google button, for the bottom of the sign-in and sign-up cards. */
@Composable
internal fun GoogleSignInSection(
    state: AuthUiState,
    onGoogleSignIn: (Activity) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!state.googleAvailable) return
    val activity = LocalActivity.current ?: return
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            HorizontalDivider(Modifier.weight(1f))
            Text(
                text = stringResource(R.string.auth_or),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            HorizontalDivider(Modifier.weight(1f))
        }
        SecondaryButton(
            text = stringResource(R.string.auth_google_action),
            onClick = { onGoogleSignIn(activity) },
            enabled = !state.loading,
            loading = state.googleLoading,
            leadingIcon = ImageVector.vectorResource(R.drawable.ic_google_logo),
            tintLeadingIcon = false,
            contentColor = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
