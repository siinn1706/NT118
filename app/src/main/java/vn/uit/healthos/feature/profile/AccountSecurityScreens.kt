package vn.uit.healthos.feature.profile

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import vn.uit.healthos.core.designsystem.component.GlassBanner
import vn.uit.healthos.core.designsystem.component.GlassBannerTone
import vn.uit.healthos.core.designsystem.component.GlassTextField
import vn.uit.healthos.core.designsystem.component.PrimaryButton
import vn.uit.healthos.core.designsystem.component.SecondaryButton
import vn.uit.healthos.core.ui.asString
import vn.uit.healthos.feature.auth.PasswordRulesView

@Composable
fun ChangePasswordScreen(
    state: AccountSecurityUiState,
    onUpdate: ((ChangePasswordForm) -> ChangePasswordForm) -> Unit,
    onSubmit: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val form = state.password
    AccountScaffold(title = stringResource(R.string.account_password_title), onBack = onBack, modifier = modifier) {
        Text(
            text = stringResource(R.string.account_password_intro),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        BentoCard(modifier = Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                PasswordField(form.current, R.string.account_password_current, enabled = !state.saving) { v ->
                    onUpdate { it.copy(current = v) }
                }
                PasswordField(form.new, R.string.auth_new_password_label, enabled = !state.saving) { v ->
                    onUpdate { it.copy(new = v) }
                }
                PasswordRulesView(checklist = form.checklist)
                PasswordField(form.confirm, R.string.auth_confirm_password_label, enabled = !state.saving) { v ->
                    onUpdate { it.copy(confirm = v) }
                }
            }
        }
        ErrorBanner(state)
        PrimaryButton(
            text = stringResource(R.string.account_password_submit),
            onClick = onSubmit,
            loading = state.saving,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
fun DeleteAccountScreen(
    state: AccountSecurityUiState,
    onUpdate: ((DeleteAccountForm) -> DeleteAccountForm) -> Unit,
    onSubmit: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val form = state.delete
    AccountScaffold(title = stringResource(R.string.account_delete_title), onBack = onBack, modifier = modifier) {
        GlassBanner(
            message = stringResource(R.string.account_delete_warning),
            tone = GlassBannerTone.Error,
            modifier = Modifier.fillMaxWidth(),
        )
        BentoCard(modifier = Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = state.accountEmail?.let { stringResource(R.string.account_delete_type_email, it) }
                        ?: state.emailError?.asString()
                        ?: stringResource(R.string.account_delete_loading_email),
                    style = MaterialTheme.typography.bodyMedium,
                )
                GlassTextField(
                    value = form.email,
                    onValueChange = { v -> onUpdate { it.copy(email = v) } },
                    label = stringResource(R.string.account_delete_email_label),
                    enabled = !state.saving,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                    modifier = Modifier.fillMaxWidth(),
                )
                PasswordField(form.password, R.string.auth_password_label, enabled = !state.saving) { v ->
                    onUpdate { it.copy(password = v) }
                }
            }
        }
        ErrorBanner(state)
        SecondaryButton(
            text = stringResource(R.string.account_delete_submit),
            onClick = onSubmit,
            destructive = true,
            enabled = state.canDelete,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun AccountScaffold(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    DetailScaffold(title = title, onBack = onBack, modifier = modifier) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(padding)
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            content = content,
        )
    }
}

@Composable
private fun ErrorBanner(state: AccountSecurityUiState) {
    state.error?.let { err ->
        GlassBanner(message = err.asString(), tone = GlassBannerTone.Error, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun PasswordField(value: String, labelRes: Int, enabled: Boolean, onChange: (String) -> Unit) {
    GlassTextField(
        value = value,
        onValueChange = onChange,
        label = stringResource(labelRes),
        enabled = enabled,
        isPassword = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        modifier = Modifier.fillMaxWidth(),
    )
}
