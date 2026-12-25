package vn.uit.healthos.feature.profile

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import vn.uit.healthos.R
import vn.uit.healthos.core.network.ApiResult
import vn.uit.healthos.core.network.toUiText
import vn.uit.healthos.core.ui.UiText
import vn.uit.healthos.feature.auth.PasswordChecklist
import javax.inject.Inject

data class ChangePasswordForm(
    val current: String = "",
    val new: String = "",
    val confirm: String = "",
) {
    val checklist: PasswordChecklist get() = PasswordChecklist.evaluate(new)
}

data class DeleteAccountForm(
    val email: String = "",
    val password: String = "",
)

data class AccountSecurityUiState(
    val password: ChangePasswordForm = ChangePasswordForm(),
    val delete: DeleteAccountForm = DeleteAccountForm(),
    /** The account email, which the user types again to confirm a deletion; null until the profile loads. */
    val accountEmail: String? = null,
    /** Why the account email could not be loaded; deletion stays unavailable until the screen is reopened. */
    val emailError: UiText? = null,
    val saving: Boolean = false,
    val error: UiText? = null,
) {
    /** Deleting is offered only once the typed email matches the account and a password is entered. */
    val canDelete: Boolean
        get() = !saving && accountEmail != null && delete.password.isNotEmpty() &&
            delete.email.trim().equals(accountEmail, ignoreCase = true)
}

sealed interface AccountSecurityEvent {
    data object PasswordChanged : AccountSecurityEvent
    data object AccountDeleted : AccountSecurityEvent
}

/** Why a password change cannot be sent yet, or null when it can. */
internal fun ChangePasswordForm.problem(): Int? = when {
    current.isEmpty() -> R.string.account_password_error_current
    !checklist.allSatisfied -> R.string.account_password_error_rules
    new != confirm -> R.string.account_password_error_mismatch
    new == current -> R.string.error_password_unchanged
    else -> null
}

@HiltViewModel
class AccountSecurityViewModel @Inject constructor(
    private val accountRepository: AccountRepository,
    private val profileRepository: ProfileRepository,
) : ViewModel() {

    private val _state = MutableStateFlow(AccountSecurityUiState())
    val state: StateFlow<AccountSecurityUiState> = _state.asStateFlow()

    private val _events = Channel<AccountSecurityEvent>(Channel.BUFFERED)
    val events: Flow<AccountSecurityEvent> = _events.receiveAsFlow()

    init {
        viewModelScope.launch {
            when (val res = profileRepository.getProfile()) {
                is ApiResult.Success -> _state.update { it.copy(accountEmail = res.data.email) }
                is ApiResult.Failure -> _state.update { it.copy(emailError = res.error.toUiText()) }
            }
        }
    }

    fun updatePassword(transform: (ChangePasswordForm) -> ChangePasswordForm) {
        _state.update { it.copy(password = transform(it.password), error = null) }
    }

    fun updateDelete(transform: (DeleteAccountForm) -> DeleteAccountForm) {
        _state.update { it.copy(delete = transform(it.delete), error = null) }
    }

    fun changePassword() {
        val s = _state.value
        if (s.saving) return
        s.password.problem()?.let { res ->
            _state.update { it.copy(error = UiText.Res(res)) }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(saving = true, error = null) }
            when (val res = accountRepository.changePassword(s.password.current, s.password.new)) {
                is ApiResult.Success -> {
                    _state.update { it.copy(saving = false, password = ChangePasswordForm()) }
                    _events.send(AccountSecurityEvent.PasswordChanged)
                }
                is ApiResult.Failure -> _state.update { it.copy(saving = false, error = res.error.toUiText()) }
            }
        }
    }

    fun deleteAccount() {
        val s = _state.value
        if (!s.canDelete) return
        viewModelScope.launch {
            _state.update { it.copy(saving = true, error = null) }
            when (val res = accountRepository.deleteAccount(s.delete.email, s.delete.password)) {
                is ApiResult.Success -> {
                    _state.update { it.copy(saving = false, delete = DeleteAccountForm()) }
                    _events.send(AccountSecurityEvent.AccountDeleted)
                }
                is ApiResult.Failure -> _state.update {
                    // The server asks for an emailed code only when the account has no password to check (Google).
                    val error = if (res.error.code == "OTP_REQUIRED") {
                        UiText.Res(R.string.error_password_not_set)
                    } else {
                        res.error.toUiText()
                    }
                    it.copy(saving = false, error = error)
                }
            }
        }
    }
}
