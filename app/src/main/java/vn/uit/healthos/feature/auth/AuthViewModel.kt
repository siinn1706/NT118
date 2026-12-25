package vn.uit.healthos.feature.auth

import android.app.Activity
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import vn.uit.healthos.R
import vn.uit.healthos.core.network.ApiError
import vn.uit.healthos.core.network.ApiResult
import javax.inject.Inject
import vn.uit.healthos.core.network.toUiText
import vn.uit.healthos.core.ui.UiText

enum class OtpPurpose(val apiValue: String) {
    SIGNUP("signup"),
    RESET_PASSWORD("reset_password"),
}

data class PasswordChecklist(
    val minLength: Boolean = false,
    val hasUpper: Boolean = false,
    val hasLower: Boolean = false,
    val hasDigit: Boolean = false,
    val hasSpecial: Boolean = false,
) {
    val allSatisfied: Boolean get() = minLength && hasUpper && hasLower && hasDigit && hasSpecial

    companion object {
        private val SPECIAL_REGEX = Regex("[!@#\$%^&*()_+\\-=\\[\\]{}|;:,.<>?]")

        fun evaluate(password: String): PasswordChecklist = PasswordChecklist(
            minLength = password.length in 8..128,
            hasUpper = password.any { it.isUpperCase() },
            hasLower = password.any { it.isLowerCase() },
            hasDigit = password.any { it.isDigit() },
            hasSpecial = SPECIAL_REGEX.containsMatchIn(password),
        )
    }
}

data class AuthUiState(
    // Sign In
    val identifier: String = "",
    val password: String = "",
    // Sign Up
    val displayName: String = "",
    val username: String = "",
    val email: String = "",
    val signUpPassword: String = "",
    val signUpConfirmPassword: String = "",
    val emailAvailable: Boolean? = null,
    val usernameAvailable: Boolean? = null,
    // OTP
    val otpEmail: String = "",
    val otpPurpose: OtpPurpose = OtpPurpose.SIGNUP,
    val otpCode: String = "",
    val otpResendSeconds: Int = 0,
    val debugOtpHint: String? = null,
    // MFA
    val mfaChallengeId: String = "",
    val mfaCode: String = "",
    val mfaExpiresInSeconds: Int = 300,
    /** Set when sign-in was refused because the account is waiting to be deleted; it authorizes one restore. */
    val restoreTicket: String? = null,
    /** The account was just restored, but MFA still asks for a fresh code before a session is issued. */
    val accountRestored: Boolean = false,
    // Forgot Password
    val resetEmail: String = "",
    val resetNewPassword: String = "",
    val resetConfirmPassword: String = "",
    val resetOtpVerified: Boolean = false,
    val resetToken: String? = null,
    // Google
    /** Whether this build can sign in with Google at all. */
    val googleAvailable: Boolean = false,
    /** [loading] was started by the Google button, so the spinner belongs there. */
    val googleLoading: Boolean = false,
    // Shared status
    val loading: Boolean = false,
    val errorMessage: UiText? = null,
    val fieldErrors: Map<String, String> = emptyMap(),
) {
    val signUpPasswordChecklist: PasswordChecklist
        get() = PasswordChecklist.evaluate(signUpPassword)

    val resetPasswordChecklist: PasswordChecklist
        get() = PasswordChecklist.evaluate(resetNewPassword)
}

sealed interface AuthNavEvent {
    data object ToHome : AuthNavEvent
    data object ToOnboarding : AuthNavEvent
    data object ToMfa : AuthNavEvent
    data object ToOtp : AuthNavEvent
    data object ToResetNewPassword : AuthNavEvent
}

@HiltViewModel
class AuthViewModel @Inject constructor(
    private val repository: AuthRepository,
    private val googleSignIn: GoogleSignIn,
) : ViewModel() {

    private val _state = MutableStateFlow(AuthUiState(googleAvailable = googleSignIn.isConfigured))
    val state: StateFlow<AuthUiState> = _state.asStateFlow()

    private val _events = Channel<AuthNavEvent>(Channel.BUFFERED)
    val events: Flow<AuthNavEvent> = _events.receiveAsFlow()

    private var cooldownJob: Job? = null
    private var emailCheckJob: Job? = null
    private var usernameCheckJob: Job? = null

    /** The Google account of the current attempt; restoring a pending deletion signs in with it a second time. */
    private var googleIdentity: GoogleIdentity? = null

    fun onIdentifierChange(value: String) {
        _state.update {
            it.copy(
                identifier = value,
                restoreTicket = null,
                errorMessage = null,
                fieldErrors = it.fieldErrors - "identifier",
            )
        }
    }

    fun onPasswordChange(value: String) {
        _state.update {
            it.copy(
                password = value,
                restoreTicket = null,
                errorMessage = null,
                fieldErrors = it.fieldErrors - "password",
            )
        }
    }

    fun onDisplayNameChange(value: String) {
        _state.update { it.copy(displayName = value, errorMessage = null, fieldErrors = it.fieldErrors - "name") }
    }

    fun onUsernameChange(value: String) {
        _state.update {
            it.copy(
                username = value,
                usernameAvailable = null,
                errorMessage = null,
                fieldErrors = it.fieldErrors - "username",
            )
        }
        usernameCheckJob?.cancel()
        val trimmed = value.trim()
        if (trimmed.length >= 3 && !isValidUsername(trimmed)) {
            // The server answers "not available" for a malformed name too, which would read as "already taken".
            _state.update { it.copy(fieldErrors = it.fieldErrors + ("username" to "INVALID_USERNAME")) }
        } else if (trimmed.length >= 3) {
            usernameCheckJob = viewModelScope.launch {
                delay(400)
                when (val res = repository.checkUsernameAvailable(trimmed)) {
                    is ApiResult.Success -> _state.update { s ->
                        if (s.username.trim() == trimmed) s.copy(usernameAvailable = res.data) else s
                    }
                    is ApiResult.Failure -> Unit
                }
            }
        }
    }

    fun onEmailChange(value: String) {
        _state.update {
            it.copy(
                email = value,
                emailAvailable = null,
                errorMessage = null,
                fieldErrors = it.fieldErrors - "email",
            )
        }
        emailCheckJob?.cancel()
        val trimmed = value.trim()
        if (isValidEmail(trimmed)) {
            emailCheckJob = viewModelScope.launch {
                delay(400)
                when (val res = repository.checkEmailAvailable(trimmed)) {
                    is ApiResult.Success -> _state.update { s ->
                        if (s.email.trim() == trimmed) s.copy(emailAvailable = res.data) else s
                    }
                    is ApiResult.Failure -> Unit
                }
            }
        }
    }

    fun onSignUpPasswordChange(value: String) {
        _state.update {
            it.copy(signUpPassword = value, errorMessage = null, fieldErrors = it.fieldErrors - "signUpPassword")
        }
    }

    fun onSignUpConfirmPasswordChange(value: String) {
        _state.update {
            it.copy(
                signUpConfirmPassword = value,
                errorMessage = null,
                fieldErrors = it.fieldErrors - "signUpConfirmPassword",
            )
        }
    }

    fun onOtpCodeChange(value: String) {
        val digits = value.filter { it.isDigit() }.take(6)
        _state.update { it.copy(otpCode = digits, errorMessage = null, fieldErrors = it.fieldErrors - "otp") }
    }

    fun onMfaCodeChange(value: String) {
        _state.update { it.copy(mfaCode = value.take(64), errorMessage = null, fieldErrors = it.fieldErrors - "mfa") }
    }

    fun onResetEmailChange(value: String) {
        _state.update { it.copy(resetEmail = value, errorMessage = null, fieldErrors = it.fieldErrors - "resetEmail") }
    }

    fun onResetNewPasswordChange(value: String) {
        _state.update {
            it.copy(resetNewPassword = value, errorMessage = null, fieldErrors = it.fieldErrors - "resetNewPassword")
        }
    }

    fun onResetConfirmPasswordChange(value: String) {
        _state.update {
            it.copy(
                resetConfirmPassword = value,
                errorMessage = null,
                fieldErrors = it.fieldErrors - "resetConfirmPassword",
            )
        }
    }

    fun clearErrors() {
        _state.update { it.copy(restoreTicket = null, errorMessage = null, fieldErrors = emptyMap()) }
    }

    /** Resets stale forgot-password verification state when entering the forgot-password flow fresh. */
    fun startForgotPassword() {
        googleIdentity = null
        _state.update {
            it.copy(
                resetOtpVerified = false,
                resetToken = null,
                resetNewPassword = "",
                resetConfirmPassword = "",
                // The old password is about to be replaced, so a later restore must not sign in with it.
                password = "",
                restoreTicket = null,
                errorMessage = null,
                fieldErrors = emptyMap(),
            )
        }
    }

    fun signIn() {
        val s = _state.value
        if (s.loading) return
        val errors = mutableMapOf<String, String>()
        if (s.identifier.isBlank()) errors["identifier"] = "EMPTY"
        if (s.password.isEmpty()) errors["password"] = "EMPTY"
        if (errors.isNotEmpty()) {
            _state.update { it.copy(fieldErrors = errors) }
            return
        }

        googleIdentity = null
        _state.update {
            it.copy(
                loading = true,
                restoreTicket = null,
                accountRestored = false,
                errorMessage = null,
                fieldErrors = emptyMap(),
            )
        }
        viewModelScope.launch { applySignIn(repository.login(s.identifier, s.password)) }
    }

    /** Shows Google's account sheet over [activity], then signs in or creates the account on first use. */
    fun signInWithGoogle(activity: Activity) {
        if (_state.value.loading) return
        googleIdentity = null
        _state.update {
            it.copy(
                loading = true,
                googleLoading = true,
                restoreTicket = null,
                accountRestored = false,
                errorMessage = null,
                fieldErrors = emptyMap(),
            )
        }
        viewModelScope.launch {
            when (val result = googleSignIn.requestIdentity(activity)) {
                is GoogleSignInResult.Success -> {
                    googleIdentity = result.identity
                    applySignIn(repository.loginWithGoogle(result.identity))
                }
                GoogleSignInResult.Cancelled -> Unit
                GoogleSignInResult.Unavailable ->
                    _state.update { it.copy(errorMessage = UiText.Res(R.string.error_google_no_account)) }
                GoogleSignInResult.Failed ->
                    _state.update { it.copy(errorMessage = UiText.Res(R.string.error_google_failed)) }
            }
            _state.update { it.copy(loading = false, googleLoading = false) }
        }
    }

    /**
     * Cancels the pending deletion, then signs in again with the same Google account or the credentials still on
     * screen: restoring revokes every earlier token, so the server only issues a session on a new sign-in.
     */
    fun restoreAccount() {
        val s = _state.value
        val ticket = s.restoreTicket ?: return
        if (s.loading) return
        _state.update { it.copy(loading = true, errorMessage = null, fieldErrors = emptyMap()) }
        viewModelScope.launch {
            when (val result = repository.restoreAccount(ticket)) {
                is ApiResult.Success -> {
                    _state.update { it.copy(restoreTicket = null, accountRestored = true) }
                    applySignIn(
                        googleIdentity?.let { repository.loginWithGoogle(it) }
                            ?: repository.login(s.identifier, s.password),
                    )
                }
                is ApiResult.Failure -> _state.update {
                    it.copy(
                        loading = false,
                        // A rejected ticket is spent or expired; signing in again issues a new one.
                        restoreTicket = ticket.takeIf { result.error.isRetryable },
                        errorMessage = if (result.error.httpStatus == 401) {
                            UiText.Res(R.string.error_restore_expired)
                        } else {
                            result.error.toUiText()
                        },
                    )
                }
            }
        }
    }

    private suspend fun applySignIn(result: ApiResult<LoginOutcome>) {
        when (result) {
            is ApiResult.Success -> {
                when (val outcome = result.data) {
                    is LoginOutcome.SignedIn -> {
                        googleIdentity = null
                        _state.update { it.copy(loading = false, password = "") }
                        emitPostAuthRoute(outcome.token.onboardingStatus)
                    }
                    is LoginOutcome.MfaRequired -> {
                        _state.update {
                            it.copy(
                                loading = false,
                                mfaChallengeId = outcome.challengeId,
                                mfaExpiresInSeconds = outcome.expiresInSeconds,
                                mfaCode = "",
                            )
                        }
                        _events.send(AuthNavEvent.ToMfa)
                    }
                }
            }
            is ApiResult.Failure -> applyFailure(result.error, AuthForm.SIGN_IN)
        }
    }

    fun verifyMfa() {
        val s = _state.value
        if (s.loading) return
        if (s.mfaCode.trim().length < 6) {
            _state.update { it.copy(fieldErrors = mapOf("mfa" to "INVALID_CODE")) }
            return
        }
        _state.update { it.copy(loading = true, errorMessage = null, fieldErrors = emptyMap()) }
        viewModelScope.launch {
            when (val result = repository.verifyMfa(s.mfaChallengeId, s.mfaCode)) {
                is ApiResult.Success -> {
                    googleIdentity = null
                    _state.update { it.copy(loading = false, mfaCode = "", password = "") }
                    emitPostAuthRoute(result.data.onboardingStatus)
                }
                is ApiResult.Failure -> applyFailure(result.error, AuthForm.MFA)
            }
        }
    }

    fun requestSignUpOtp() {
        val s = _state.value
        if (s.loading) return
        val errors = mutableMapOf<String, String>()
        if (s.displayName.isBlank()) errors["name"] = "EMPTY"
        when {
            s.username.trim().length < 3 -> errors["username"] = "TOO_SHORT"
            !isValidUsername(s.username.trim()) -> errors["username"] = "INVALID_USERNAME"
            s.usernameAvailable == false -> errors["username"] = "TAKEN"
        }
        if (!isValidEmail(s.email.trim())) errors["email"] = "INVALID_EMAIL"
        if (s.emailAvailable == false) errors["email"] = "TAKEN"
        if (!s.signUpPasswordChecklist.allSatisfied) errors["signUpPassword"] = "WEAK_PASSWORD"
        if (s.signUpConfirmPassword != s.signUpPassword) errors["signUpConfirmPassword"] = "MISMATCH"
        if (errors.isNotEmpty()) {
            _state.update { it.copy(fieldErrors = errors) }
            return
        }

        _state.update { it.copy(loading = true, errorMessage = null, fieldErrors = emptyMap()) }
        viewModelScope.launch {
            when (
                val result = repository.requestSignupOtp(
                    email = s.email,
                    name = s.displayName,
                    username = s.username,
                    password = s.signUpPassword,
                )
            ) {
                is ApiResult.Success -> {
                    _state.update {
                        it.copy(
                            loading = false,
                            otpEmail = s.email.trim().lowercase(),
                            otpPurpose = OtpPurpose.SIGNUP,
                            otpCode = "",
                            debugOtpHint = result.data.otp,
                        )
                    }
                    startResendCooldown()
                    _events.send(AuthNavEvent.ToOtp)
                }
                is ApiResult.Failure -> applyFailure(result.error, AuthForm.SIGN_UP)
            }
        }
    }

    fun requestResetOtp() {
        val s = _state.value
        if (s.loading) return
        val email = s.resetEmail.trim()
        if (!isValidEmail(email)) {
            _state.update { it.copy(fieldErrors = mapOf("resetEmail" to "INVALID_EMAIL")) }
            return
        }
        _state.update { it.copy(loading = true, errorMessage = null, fieldErrors = emptyMap()) }
        viewModelScope.launch {
            when (val result = repository.requestResetOtp(email)) {
                is ApiResult.Success -> {
                    _state.update {
                        it.copy(
                            loading = false,
                            otpEmail = email.lowercase(),
                            otpPurpose = OtpPurpose.RESET_PASSWORD,
                            otpCode = "",
                            resetOtpVerified = false,
                            resetToken = null,
                            debugOtpHint = result.data.otp,
                        )
                    }
                    startResendCooldown()
                    _events.send(AuthNavEvent.ToOtp)
                }
                is ApiResult.Failure -> applyFailure(result.error, AuthForm.FORGOT_EMAIL)
            }
        }
    }

    fun resendOtp() {
        val s = _state.value
        if (s.otpResendSeconds > 0 || s.loading) return
        _state.update { it.copy(loading = true, errorMessage = null) }
        viewModelScope.launch {
            val result = when (s.otpPurpose) {
                OtpPurpose.SIGNUP -> repository.requestSignupOtp(
                    email = s.otpEmail,
                    name = s.displayName,
                    username = s.username,
                    password = s.signUpPassword,
                )
                OtpPurpose.RESET_PASSWORD -> repository.requestResetOtp(s.otpEmail)
            }
            when (result) {
                is ApiResult.Success -> {
                    _state.update { it.copy(loading = false, debugOtpHint = result.data.otp) }
                    startResendCooldown()
                }
                is ApiResult.Failure -> applyFailure(result.error, AuthForm.OTP)
            }
        }
    }

    fun verifyOtp() {
        val s = _state.value
        if (s.loading) return
        if (s.otpCode.length != 6) {
            _state.update { it.copy(fieldErrors = mapOf("otp" to "INVALID_OTP")) }
            return
        }
        _state.update { it.copy(loading = true, errorMessage = null, fieldErrors = emptyMap()) }
        viewModelScope.launch {
            when (s.otpPurpose) {
                OtpPurpose.SIGNUP -> {
                    when (val res = repository.verifySignupOtp(s.otpEmail, s.otpCode)) {
                        is ApiResult.Success -> {
                            _state.update { it.copy(loading = false, otpCode = "", signUpPassword = "") }
                            emitPostAuthRoute(res.data.onboardingStatus)
                        }
                        is ApiResult.Failure -> applyFailure(res.error, AuthForm.OTP)
                    }
                }
                OtpPurpose.RESET_PASSWORD -> {
                    when (val res = repository.verifyResetOtp(s.otpEmail, s.otpCode)) {
                        is ApiResult.Success -> {
                            val token = res.data.resetToken?.takeIf { it.isNotBlank() }
                            if (token == null) {
                                _state.update {
                                    it.copy(
                                        loading = false,
                                        errorMessage = UiText.Res(R.string.error_unexpected_response),
                                    )
                                }
                            } else {
                                _state.update {
                                    it.copy(
                                        loading = false,
                                        otpCode = "",
                                        resetOtpVerified = true,
                                        resetToken = token,
                                        resetNewPassword = "",
                                        resetConfirmPassword = "",
                                    )
                                }
                                _events.send(AuthNavEvent.ToResetNewPassword)
                            }
                        }
                        is ApiResult.Failure -> applyFailure(res.error, AuthForm.OTP)
                    }
                }
            }
        }
    }

    fun submitResetPassword() {
        val s = _state.value
        if (s.loading) return
        val errors = mutableMapOf<String, String>()
        if (!s.resetPasswordChecklist.allSatisfied) errors["resetNewPassword"] = "WEAK_PASSWORD"
        if (s.resetConfirmPassword != s.resetNewPassword) errors["resetConfirmPassword"] = "MISMATCH"
        if (errors.isNotEmpty()) {
            _state.update { it.copy(fieldErrors = errors) }
            return
        }
        val token = s.resetToken?.takeIf { it.isNotBlank() }
        if (token == null) {
            _state.update {
                it.copy(
                    resetOtpVerified = false,
                    errorMessage = UiText.Res(R.string.error_otp_required),
                )
            }
            return
        }
        _state.update { it.copy(loading = true, errorMessage = null, fieldErrors = emptyMap()) }
        viewModelScope.launch {
            when (val res = repository.resetPassword(s.otpEmail, s.resetNewPassword, token)) {
                is ApiResult.Success -> when (val outcome = res.data) {
                    is LoginOutcome.SignedIn -> {
                        _state.update {
                            it.copy(
                                loading = false,
                                resetOtpVerified = false,
                                resetToken = null,
                                resetNewPassword = "",
                                resetConfirmPassword = "",
                            )
                        }
                        emitPostAuthRoute(outcome.token.onboardingStatus)
                    }
                    is LoginOutcome.MfaRequired -> {
                        _state.update {
                            it.copy(
                                loading = false,
                                resetOtpVerified = false,
                                resetToken = null,
                                resetNewPassword = "",
                                resetConfirmPassword = "",
                                mfaChallengeId = outcome.challengeId,
                                mfaCode = "",
                                mfaExpiresInSeconds = outcome.expiresInSeconds,
                            )
                        }
                        _events.send(AuthNavEvent.ToMfa)
                    }
                }
                is ApiResult.Failure -> {
                    if (res.error.code == "RESET_TOKEN_INVALID" || res.error.code == "OTP_REQUIRED") {
                        _state.update {
                            it.copy(
                                loading = false,
                                resetOtpVerified = false,
                                resetToken = null,
                                errorMessage = UiText.Res(R.string.error_otp_required),
                                fieldErrors = emptyMap(),
                            )
                        }
                    } else {
                        applyFailure(res.error, AuthForm.RESET_PASSWORD)
                    }
                }
            }
        }
    }

    private suspend fun emitPostAuthRoute(onboardingStatus: String) {
        if (onboardingStatus.equals("completed", ignoreCase = true)) {
            _events.send(AuthNavEvent.ToHome)
        } else {
            _events.send(AuthNavEvent.ToOnboarding)
        }
    }

    private enum class AuthForm {
        SIGN_IN,
        SIGN_UP,
        OTP,
        MFA,
        FORGOT_EMAIL,
        RESET_PASSWORD,
    }

    private fun applyFailure(error: ApiError, form: AuthForm) {
        val mapped = error.fieldErrors.entries.associate { (rawKey, _) ->
            mapBackendFieldKey(rawKey, form) to "INVALID"
        }
        _state.update {
            // Restoring signs in again, so it needs a Google account or a typed password (MFA after a reset has none).
            val canSignInAgain = googleIdentity != null || it.password.isNotEmpty()
            val ticket = error.restoreTicket()
                ?.takeIf { (form == AuthForm.SIGN_IN || form == AuthForm.MFA) && canSignInAgain }
            it.copy(
                loading = false,
                restoreTicket = ticket,
                errorMessage = when {
                    ticket != null -> UiText.Res(R.string.error_account_restorable)
                    // The reset already stored the new password, so that is the one to sign in with.
                    error.code == "ACCOUNT_PENDING_DELETION" && (form == AuthForm.RESET_PASSWORD || form == AuthForm.MFA) ->
                        UiText.Res(R.string.error_account_pending_deletion_after_reset)
                    else -> error.toUiText()
                },
                // Server field messages are English prose; the screens only need to know which field failed.
                fieldErrors = mapped,
            )
        }
    }

    private fun ApiError.restoreTicket(): String? =
        ((details as? JsonObject)?.get("restore_ticket") as? JsonPrimitive)
            ?.contentOrNull
            ?.takeIf { code == "ACCOUNT_PENDING_DELETION" && it.isNotBlank() }

    private fun mapBackendFieldKey(key: String, form: AuthForm): String = when (form) {
        AuthForm.SIGN_IN -> when (key) {
            "email", "username" -> "identifier"
            else -> key
        }
        AuthForm.SIGN_UP -> when (key) {
            "password" -> "signUpPassword"
            else -> key
        }
        AuthForm.OTP -> when (key) {
            "code", "otp" -> "otp"
            else -> key
        }
        AuthForm.MFA -> when (key) {
            "code", "mfa_code", "mfa" -> "mfa"
            else -> key
        }
        AuthForm.FORGOT_EMAIL -> when (key) {
            "email" -> "resetEmail"
            else -> key
        }
        AuthForm.RESET_PASSWORD -> when (key) {
            "new_password", "password" -> "resetNewPassword"
            "email" -> "resetEmail"
            else -> key
        }
    }

    private fun startResendCooldown() {
        cooldownJob?.cancel()
        cooldownJob = viewModelScope.launch {
            for (sec in 60 downTo 0) {
                _state.update { it.copy(otpResendSeconds = sec) }
                if (sec > 0) delay(1_000)
            }
        }
    }

    /** The server's own rule: it lower-cases the name, then wants 3-30 of a-z, 0-9 and "_", starting with a letter. */
    private fun isValidUsername(username: String): Boolean = USERNAME_REGEX.matches(username.lowercase())

    private fun isValidEmail(email: String): Boolean {
        val at = email.indexOf('@')
        val dot = email.lastIndexOf('.')
        return at > 0 && dot > at + 1 && dot < email.length - 1 && !email.contains(' ')
    }

    private companion object {
        val USERNAME_REGEX = Regex("^[a-z][a-z0-9_]{2,29}$")
    }
}
