package vn.uit.healthos.feature.auth

import android.app.Activity
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.NoCredentialException
import app.cash.turbine.test
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import vn.uit.healthos.core.network.ApiError
import vn.uit.healthos.core.network.ApiResult
import vn.uit.healthos.core.network.AuthTokenDto
import vn.uit.healthos.core.network.DataEnvelope
import vn.uit.healthos.core.network.SessionReplacement
import vn.uit.healthos.R
import vn.uit.healthos.core.ui.UiText

@OptIn(ExperimentalCoroutinesApi::class)
class AuthViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun signInWithCompletedOnboardingEmitsToHome() = runTest {
        val repo = FakeAuthRepository(
            loginResult = ApiResult.Success(
                LoginOutcome.SignedIn(sampleToken(onboardingStatus = "completed")),
            ),
        )
        val vm = AuthViewModel(repo, FakeGoogleSignIn())
        vm.onIdentifierChange("alice@example.com")
        vm.onPasswordChange("Secret!123")

        vm.events.test {
            vm.signIn()
            advanceUntilIdle()
            assertEquals(AuthNavEvent.ToHome, awaitItem())
            assertFalse(vm.state.value.loading)
        }
    }

    @Test
    fun signInWithPendingOnboardingEmitsToOnboarding() = runTest {
        val repo = FakeAuthRepository(
            loginResult = ApiResult.Success(
                LoginOutcome.SignedIn(sampleToken(onboardingStatus = "pending")),
            ),
        )
        val vm = AuthViewModel(repo, FakeGoogleSignIn())
        vm.onIdentifierChange("newuser@example.com")
        vm.onPasswordChange("Secret!123")

        vm.events.test {
            vm.signIn()
            advanceUntilIdle()
            assertEquals(AuthNavEvent.ToOnboarding, awaitItem())
        }
    }

    @Test
    fun signInMfaBranchNavigatesToMfaAndCompletesAfterCode() = runTest {
        val repo = FakeAuthRepository(
            loginResult = ApiResult.Success(
                LoginOutcome.MfaRequired(challengeId = "ch-42", expiresInSeconds = 300),
            ),
            mfaResult = ApiResult.Success(sampleToken(onboardingStatus = "completed")),
        )
        val vm = AuthViewModel(repo, FakeGoogleSignIn())
        vm.onIdentifierChange("mfa@example.com")
        vm.onPasswordChange("Secret!123")

        vm.events.test {
            vm.signIn()
            advanceUntilIdle()
            assertEquals(AuthNavEvent.ToMfa, awaitItem())
            assertEquals("ch-42", vm.state.value.mfaChallengeId)

            vm.onMfaCodeChange("123456")
            vm.verifyMfa()
            advanceUntilIdle()
            assertEquals(AuthNavEvent.ToHome, awaitItem())
        }
    }

    @Test
    fun signInFailureSurfacesErrorMessage() = runTest {
        val repo = FakeAuthRepository(
            loginResult = ApiResult.Failure(ApiError("INVALID_CREDENTIALS", "Sai thông tin đăng nhập", 401)),
        )
        val vm = AuthViewModel(repo, FakeGoogleSignIn())
        vm.onIdentifierChange("alice@example.com")
        vm.onPasswordChange("wrong")

        vm.signIn()
        advanceUntilIdle()

        assertFalse(vm.state.value.loading)
        assertEquals(UiText.Res(R.string.error_invalid_credentials), vm.state.value.errorMessage)
    }

    @Test
    fun signInRejectsBlankInputsWithoutCallingRepository() = runTest {
        val repo = FakeAuthRepository()
        val vm = AuthViewModel(repo, FakeGoogleSignIn())

        vm.signIn()
        advanceUntilIdle()

        assertTrue(vm.state.value.fieldErrors.containsKey("identifier"))
        assertTrue(vm.state.value.fieldErrors.containsKey("password"))
        assertEquals(0, repo.loginCalls)
    }

    @Test
    fun resetPasswordSendsTicketAndRoutesMfaChallenge() = runTest {
        val repo = FakeAuthRepository(
            verifyResetOtpResult = ApiResult.Success(
                OtpVerifiedDto(email = "mfa@example.com", nextStep = "reset_password", resetToken = "ticket-xyz-123456"),
            ),
            resetPasswordResult = ApiResult.Success(
                LoginOutcome.MfaRequired(challengeId = "ch-reset", expiresInSeconds = 300),
            ),
        )
        val vm = AuthViewModel(repo, FakeGoogleSignIn())
        vm.onResetEmailChange("mfa@example.com")
        vm.events.test {
            vm.requestResetOtp()
            advanceUntilIdle()
            assertEquals(AuthNavEvent.ToOtp, awaitItem())

            vm.onOtpCodeChange("123456")
            vm.verifyOtp()
            advanceUntilIdle()
            assertEquals(AuthNavEvent.ToResetNewPassword, awaitItem())
            assertEquals("ticket-xyz-123456", vm.state.value.resetToken)

            vm.onResetNewPasswordChange("StrongPass!123")
            vm.onResetConfirmPasswordChange("StrongPass!123")
            vm.submitResetPassword()
            advanceUntilIdle()
            assertEquals(AuthNavEvent.ToMfa, awaitItem())
            assertEquals("ticket-xyz-123456", repo.lastResetToken)
            assertEquals(null, vm.state.value.resetToken)
            assertFalse(vm.state.value.resetOtpVerified)
            assertEquals("ch-reset", vm.state.value.mfaChallengeId)
        }
    }

    @Test
    fun resetPasswordInvalidTicketResetsToVerifyOtpState() = runTest {
        val repo = FakeAuthRepository(
            verifyResetOtpResult = ApiResult.Success(
                OtpVerifiedDto(email = "u@example.com", nextStep = "reset_password", resetToken = "expired-ticket"),
            ),
            resetPasswordResult = ApiResult.Failure(ApiError("RESET_TOKEN_INVALID", "Invalid", 400)),
        )
        val vm = AuthViewModel(repo, FakeGoogleSignIn())
        vm.onResetEmailChange("u@example.com")
        vm.requestResetOtp()
        advanceUntilIdle()
        vm.onOtpCodeChange("123456")
        vm.verifyOtp()
        advanceUntilIdle()

        vm.onResetNewPasswordChange("StrongPass!123")
        vm.onResetConfirmPasswordChange("StrongPass!123")
        vm.submitResetPassword()
        advanceUntilIdle()

        assertFalse(vm.state.value.resetOtpVerified)
        assertEquals(null, vm.state.value.resetToken)
        assertEquals(UiText.Res(R.string.error_otp_required), vm.state.value.errorMessage)
    }

    @Test
    fun startForgotPasswordClearsStaleResetVerificationState() = runTest {
        val repo = FakeAuthRepository(
            verifyResetOtpResult = ApiResult.Success(
                OtpVerifiedDto(email = "u@example.com", nextStep = "reset_password", resetToken = "ticket-123"),
            ),
        )
        val vm = AuthViewModel(repo, FakeGoogleSignIn())
        vm.onResetEmailChange("u@example.com")
        vm.requestResetOtp()
        advanceUntilIdle()
        vm.onOtpCodeChange("123456")
        vm.verifyOtp()
        advanceUntilIdle()
        assertTrue(vm.state.value.resetOtpVerified)
        assertEquals("ticket-123", vm.state.value.resetToken)

        vm.startForgotPassword()

        assertFalse(vm.state.value.resetOtpVerified)
        assertEquals(null, vm.state.value.resetToken)
        assertEquals("", vm.state.value.resetNewPassword)
        assertEquals("", vm.state.value.resetConfirmPassword)
    }

    @Test
    fun malformedUsernameIsCalledInvalidInsteadOfTaken() = runTest {
        val viewModel = AuthViewModel(FakeAuthRepository(), FakeGoogleSignIn())

        for (name in listOf("1abc", "nam nguyen", "nguyễn", "a".repeat(31))) {
            viewModel.onUsernameChange(name)
            advanceUntilIdle()
            assertEquals(name, "INVALID_USERNAME", viewModel.state.value.fieldErrors["username"])
            assertNull(name, viewModel.state.value.usernameAvailable)
        }

        viewModel.onUsernameChange("Nam_123")
        advanceUntilIdle()
        assertNull(viewModel.state.value.fieldErrors["username"])
        assertEquals(true, viewModel.state.value.usernameAvailable)
    }

    @Test
    fun passwordRulesCountOnlyTheLettersAndDigitsTheServerAccepts() {
        val checklist = PasswordChecklist.evaluate("ẤẾấế٣٤!!")
        assertFalse(checklist.hasUpper)
        assertFalse(checklist.hasLower)
        assertFalse(checklist.hasDigit)
        assertTrue(PasswordChecklist.evaluate("Abcdef1!").allSatisfied)
    }

    @Test
    fun backendFieldErrorsMapToActiveScreenKeys() = runTest {
        val signUpRepo = FakeAuthRepository(
            requestSignupOtpResult = ApiResult.Failure(
                ApiError("VALIDATION_ERROR", "Weak", 422, fieldErrors = mapOf("password" to "too weak")),
            ),
        )
        val signUpVm = AuthViewModel(signUpRepo, FakeGoogleSignIn())
        signUpVm.onDisplayNameChange("Alice")
        signUpVm.onUsernameChange("alice123")
        signUpVm.onEmailChange("alice@example.com")
        signUpVm.onSignUpPasswordChange("Strong!123")
        signUpVm.onSignUpConfirmPasswordChange("Strong!123")
        advanceUntilIdle()
        signUpVm.requestSignUpOtp()
        advanceUntilIdle()
        assertEquals("INVALID", signUpVm.state.value.fieldErrors["signUpPassword"])

        val resetEmailRepo = FakeAuthRepository(
            requestResetOtpResult = ApiResult.Failure(
                ApiError("VALIDATION_ERROR", "Bad email", 422, fieldErrors = mapOf("email" to "invalid")),
            ),
        )
        val resetEmailVm = AuthViewModel(resetEmailRepo, FakeGoogleSignIn())
        resetEmailVm.onResetEmailChange("alice@example.com")
        resetEmailVm.requestResetOtp()
        advanceUntilIdle()
        assertEquals("INVALID", resetEmailVm.state.value.fieldErrors["resetEmail"])

        val resetPwRepo = FakeAuthRepository(
            verifyResetOtpResult = ApiResult.Success(
                OtpVerifiedDto(email = "alice@example.com", nextStep = "reset_password", resetToken = "tok-1"),
            ),
            resetPasswordResult = ApiResult.Failure(
                ApiError("VALIDATION_ERROR", "Bad password", 422, fieldErrors = mapOf("new_password" to "reused")),
            ),
        )
        val resetPwVm = AuthViewModel(resetPwRepo, FakeGoogleSignIn())
        resetPwVm.onResetEmailChange("alice@example.com")
        resetPwVm.requestResetOtp()
        advanceUntilIdle()
        resetPwVm.onOtpCodeChange("123456")
        resetPwVm.verifyOtp()
        advanceUntilIdle()
        resetPwVm.onResetNewPasswordChange("Strong!123")
        resetPwVm.onResetConfirmPasswordChange("Strong!123")
        resetPwVm.submitResetPassword()
        advanceUntilIdle()
        assertEquals("INVALID", resetPwVm.state.value.fieldErrors["resetNewPassword"])

        val mfaRepo = FakeAuthRepository(
            loginResult = ApiResult.Success(LoginOutcome.MfaRequired("ch-1", 300)),
            mfaResult = ApiResult.Failure(
                ApiError("VALIDATION_ERROR", "Invalid code", 422, fieldErrors = mapOf("code" to "expired")),
            ),
        )
        val mfaVm = AuthViewModel(mfaRepo, FakeGoogleSignIn())
        mfaVm.onIdentifierChange("alice@example.com")
        mfaVm.onPasswordChange("Strong!123")
        mfaVm.signIn()
        advanceUntilIdle()
        mfaVm.onMfaCodeChange("123456")
        mfaVm.verifyMfa()
        advanceUntilIdle()
        assertEquals("INVALID", mfaVm.state.value.fieldErrors["mfa"])

        val otpRepo = FakeAuthRepository(
            verifyResetOtpResult = ApiResult.Failure(
                ApiError("VALIDATION_ERROR", "Wrong OTP", 422, fieldErrors = mapOf("code" to "wrong")),
            ),
        )
        val otpVm = AuthViewModel(otpRepo, FakeGoogleSignIn())
        otpVm.onResetEmailChange("alice@example.com")
        otpVm.requestResetOtp()
        advanceUntilIdle()
        otpVm.onOtpCodeChange("123456")
        otpVm.verifyOtp()
        advanceUntilIdle()
        assertEquals("INVALID", otpVm.state.value.fieldErrors["otp"])
    }

    @Test
    fun doubleSubmitIsIgnoredWhileLoading() = runTest {
        val gate = CompletableDeferred<ApiResult<LoginOutcome>>()
        val repo = FakeAuthRepository(loginDeferred = gate)
        val vm = AuthViewModel(repo, FakeGoogleSignIn())
        vm.onIdentifierChange("alice@example.com")
        vm.onPasswordChange("Secret!123")

        vm.signIn()
        vm.signIn()
        assertTrue(vm.state.value.loading)

        gate.complete(ApiResult.Success(LoginOutcome.SignedIn(sampleToken("completed"))))
        advanceUntilIdle()

        assertEquals(1, repo.loginCalls)
        assertFalse(vm.state.value.loading)
    }

    @Test
    fun restoringAPendingDeletionAccountSignsInAgain() = runTest {
        val repo = FakeAuthRepository(
            loginResult = ApiResult.Failure(pendingDeletion("ticket-1")),
            loginAfterRestore = ApiResult.Success(LoginOutcome.SignedIn(sampleToken("completed"))),
        )
        val vm = signInExpectingRestore(repo)

        vm.events.test {
            vm.restoreAccount()
            advanceUntilIdle()
            assertEquals(AuthNavEvent.ToHome, awaitItem())
        }
        assertEquals("ticket-1", repo.restoredWith)
        assertEquals(2, repo.loginCalls)
        assertNull(vm.state.value.restoreTicket)
        assertFalse(vm.state.value.loading)
    }

    @Test
    fun mfaAccountRestoresFromTheCodeScreenAndIsAskedForANewCode() = runTest {
        val repo = FakeAuthRepository(
            loginResult = ApiResult.Success(LoginOutcome.MfaRequired("ch-1", 300)),
            mfaResult = ApiResult.Failure(pendingDeletion("ticket-2")),
            loginAfterRestore = ApiResult.Success(LoginOutcome.MfaRequired("ch-2", 300)),
        )
        val vm = AuthViewModel(repo, FakeGoogleSignIn())
        vm.onIdentifierChange("alice@example.com")
        vm.onPasswordChange("Secret!123")
        vm.signIn()
        advanceUntilIdle()
        vm.onMfaCodeChange("123456")
        vm.verifyMfa()
        advanceUntilIdle()
        assertEquals("ticket-2", vm.state.value.restoreTicket)

        vm.restoreAccount()
        advanceUntilIdle()

        val state = vm.state.value
        assertEquals("ch-2", state.mfaChallengeId)
        assertEquals("", state.mfaCode)
        assertTrue(state.accountRestored)
        assertNull(state.restoreTicket)
    }

    @Test
    fun rejectedRestoreTicketIsDroppedButANetworkFailureKeepsIt() = runTest {
        val rejected = signInExpectingRestore(
            FakeAuthRepository(
                loginResult = ApiResult.Failure(pendingDeletion("ticket-1")),
                restoreResult = ApiResult.Failure(ApiError("AUTH_TOKEN_REVOKED", "revoked", httpStatus = 401)),
            ),
        )
        rejected.restoreAccount()
        advanceUntilIdle()
        assertNull(rejected.state.value.restoreTicket)
        assertEquals(UiText.Res(R.string.error_restore_expired), rejected.state.value.errorMessage)

        val offline = signInExpectingRestore(
            FakeAuthRepository(
                loginResult = ApiResult.Failure(pendingDeletion("ticket-1")),
                restoreResult = ApiResult.Failure(ApiError(ApiError.NETWORK, "offline")),
            ),
        )
        offline.restoreAccount()
        advanceUntilIdle()
        assertEquals("ticket-1", offline.state.value.restoreTicket)
        assertFalse(offline.state.value.loading)
    }

    @Test
    fun typingAnotherAccountDropsTheRestoreTicket() = runTest {
        val vm = signInExpectingRestore(
            FakeAuthRepository(loginResult = ApiResult.Failure(pendingDeletion("ticket-1"))),
        )
        vm.onIdentifierChange("bob@example.com")
        assertNull(vm.state.value.restoreTicket)
    }

    @Test
    fun resettingAPendingDeletionAccountPointsToTheNewPassword() = runTest {
        val vm = AuthViewModel(
            FakeAuthRepository(resetPasswordResult = ApiResult.Failure(pendingDeletion("ticket-1"))),
            FakeGoogleSignIn(),
        )
        vm.onResetEmailChange("user@example.com")
        vm.requestResetOtp()
        advanceUntilIdle()
        vm.onOtpCodeChange("123456")
        vm.verifyOtp()
        advanceUntilIdle()
        vm.onResetNewPasswordChange("Strong!123")
        vm.onResetConfirmPasswordChange("Strong!123")
        vm.submitResetPassword()
        advanceUntilIdle()

        assertNull(vm.state.value.restoreTicket)
        assertEquals(UiText.Res(R.string.error_account_pending_deletion_after_reset), vm.state.value.errorMessage)
    }

    @Test
    fun googleSignInSendsTheIdentityAndRoutesLikeAPasswordSignIn() = runTest {
        val repo = FakeAuthRepository(
            loginResult = ApiResult.Success(LoginOutcome.SignedIn(sampleToken("pending"))),
        )
        val vm = AuthViewModel(repo, FakeGoogleSignIn(GoogleSignInResult.Success(identity)))
        assertTrue(vm.state.value.googleAvailable)

        vm.events.test {
            vm.signInWithGoogle(activity)
            assertTrue(vm.state.value.googleLoading)
            advanceUntilIdle()
            assertEquals(AuthNavEvent.ToOnboarding, awaitItem())
        }
        assertEquals(listOf(identity), repo.googleLogins)
        assertFalse(vm.state.value.loading)
        assertFalse(vm.state.value.googleLoading)
    }

    @Test
    fun closingTheGoogleSheetIsSilentButARealFailureIsNot() = runTest {
        val expected = mapOf(
            GoogleSignInResult.Cancelled to null,
            GoogleSignInResult.Unavailable to UiText.Res(R.string.error_google_no_account),
            GoogleSignInResult.Failed to UiText.Res(R.string.error_google_failed),
        )
        expected.forEach { (result, message) ->
            val repo = FakeAuthRepository()
            val vm = AuthViewModel(repo, FakeGoogleSignIn(result))
            vm.signInWithGoogle(activity)
            advanceUntilIdle()
            assertEquals(message, vm.state.value.errorMessage)
            assertFalse(vm.state.value.loading)
            assertTrue(repo.googleLogins.isEmpty())
        }
    }

    @Test
    fun playServicesConfigurationErrorsAreNotMistakenForTheUserCancelling() {
        assertEquals(
            GoogleSignInResult.Failed,
            GetCredentialCancellationException("[16] Account reauth failed.").toResult(),
        )
        listOf("[16] Cancelled by user.", "activity is cancelled by the user.").forEach {
            assertEquals(GoogleSignInResult.Cancelled, GetCredentialCancellationException(it).toResult())
        }
        assertEquals(GoogleSignInResult.Unavailable, NoCredentialException().toResult())
    }

    @Test
    fun googleAccountPendingDeletionRestoresWithoutAPassword() = runTest {
        val repo = FakeAuthRepository(
            loginResult = ApiResult.Failure(pendingDeletion("ticket-1")),
            loginAfterRestore = ApiResult.Success(LoginOutcome.SignedIn(sampleToken("completed"))),
        )
        val vm = AuthViewModel(repo, FakeGoogleSignIn(GoogleSignInResult.Success(identity)))
        vm.signInWithGoogle(activity)
        advanceUntilIdle()
        assertEquals("ticket-1", vm.state.value.restoreTicket)

        vm.events.test {
            vm.restoreAccount()
            advanceUntilIdle()
            assertEquals(AuthNavEvent.ToHome, awaitItem())
        }
        assertEquals(listOf(identity, identity), repo.googleLogins)
        assertEquals(0, repo.loginCalls)
    }

    @Test
    fun aPasswordSignInAfterGoogleRestoresWithThePassword() = runTest {
        val repo = FakeAuthRepository(
            loginResult = ApiResult.Failure(pendingDeletion("ticket-1")),
            loginAfterRestore = ApiResult.Success(LoginOutcome.SignedIn(sampleToken("completed"))),
        )
        val vm = AuthViewModel(repo, FakeGoogleSignIn(GoogleSignInResult.Success(identity)))
        vm.signInWithGoogle(activity)
        advanceUntilIdle()
        vm.onIdentifierChange("alice@example.com")
        vm.onPasswordChange("Secret!123")
        vm.signIn()
        advanceUntilIdle()
        vm.restoreAccount()
        advanceUntilIdle()

        assertEquals(1, repo.googleLogins.size)
        assertEquals(2, repo.loginCalls)
    }

    @Test
    fun nonceHashIsLowercaseHexLikeTheServerExpects() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", sha256Hex("abc"))
    }

    private val identity = GoogleIdentity("id-token", "nonce")
    private val activity = Activity()

    private class FakeGoogleSignIn(
        private val result: GoogleSignInResult = GoogleSignInResult.Cancelled,
    ) : GoogleSignIn {
        override val isConfigured = true
        override suspend fun requestIdentity(activity: Activity) = result
        override suspend fun forgetAccount() = Unit
    }

    private fun TestScope.signInExpectingRestore(repo: FakeAuthRepository): AuthViewModel {
        val vm = AuthViewModel(repo, FakeGoogleSignIn())
        vm.onIdentifierChange("alice@example.com")
        vm.onPasswordChange("Secret!123")
        vm.signIn()
        advanceUntilIdle()
        assertEquals("ticket-1", vm.state.value.restoreTicket)
        assertEquals(UiText.Res(R.string.error_account_restorable), vm.state.value.errorMessage)
        return vm
    }

    private fun pendingDeletion(ticket: String) = ApiError(
        code = "ACCOUNT_PENDING_DELETION",
        message = "pending",
        httpStatus = 403,
        details = buildJsonObject { put("restore_ticket", ticket) },
    )

    @Test
    fun networkAuthRepositoryPersistsOnboardingStatusBeforeSigningIn() = runTest {
        val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
        val token = sampleToken(onboardingStatus = "pending")
        val tokenElement = json.encodeToJsonElement(AuthTokenDto.serializer(), token)
        val events = mutableListOf<String>()
        val stubApi = object : AuthApi {
            override suspend fun login(body: LoginBody): DataEnvelope<JsonElement> = DataEnvelope(tokenElement)
            override suspend fun loginWithGoogle(body: GoogleSignInBody): DataEnvelope<JsonElement> {
                assertEquals(GoogleSignInBody("id-token", "nonce"), body)
                return DataEnvelope(tokenElement)
            }
            override suspend fun loginMfa(body: MfaLoginVerifyBody): DataEnvelope<AuthTokenDto> = DataEnvelope(token)
            override suspend fun requestOtp(body: RequestOtpBody): DataEnvelope<OtpRequestedDto> =
                DataEnvelope(OtpRequestedDto())
            override suspend fun verifyOtp(body: VerifyOtpBody): DataEnvelope<JsonElement> = DataEnvelope(tokenElement)
            override suspend fun resetPassword(body: ResetPasswordBody): DataEnvelope<JsonElement> =
                DataEnvelope(tokenElement)
            override suspend fun changePassword(
                body: ChangePasswordBody,
                tag: SessionReplacement,
            ): DataEnvelope<AuthTokenDto> = DataEnvelope(token)
            override suspend fun restoreAccount(bearer: String): DataEnvelope<JsonElement> = DataEnvelope(tokenElement)
            override suspend fun logout(body: LogoutBody): DataEnvelope<JsonElement> = DataEnvelope(tokenElement)
            override suspend fun checkEmail(email: String): AvailabilityDto = AvailabilityDto(true)
            override suspend fun checkUsername(username: String): AvailabilityDto = AvailabilityDto(true)
            override suspend fun wsTicket(): DataEnvelope<WsTicketDto> = DataEnvelope(WsTicketDto("t"))
        }

        val repo = NetworkAuthRepository(
            api = stubApi,
            json = json,
            currentRefreshToken = { null },
            onSignedInCleanup = { userId -> events += "cleanup:$userId" },
            onSignedOutCleanup = {},
            saveOnboardingStatus = { status -> events += "onboarding:$status" },
            saveSession = { session -> events += "signIn:${session.userId}" },
            clearSession = {},
        )

        val expectedOrder = listOf("cleanup:u-1", "onboarding:pending", "signIn:u-1")

        assertTrue(repo.login("new@example.com", "Secret!123") is ApiResult.Success)
        assertEquals(expectedOrder, events)

        events.clear()
        assertTrue(repo.loginWithGoogle(GoogleIdentity("id-token", "nonce")) is ApiResult.Success)
        assertEquals(expectedOrder, events)

        events.clear()
        assertTrue(repo.verifyMfa("ch-1", "123456") is ApiResult.Success)
        assertEquals(expectedOrder, events)

        events.clear()
        assertTrue(repo.verifySignupOtp("new@example.com", "123456") is ApiResult.Success)
        assertEquals(expectedOrder, events)

        events.clear()
        assertTrue(repo.resetPassword("new@example.com", "Strong!123", "tok-1") is ApiResult.Success)
        assertEquals(expectedOrder, events)
    }

    private fun sampleToken(onboardingStatus: String) = AuthTokenDto(
        accessToken = "acc-1",
        refreshToken = "ref-1",
        userId = "u-1",
        email = "user@example.com",
        displayName = "Test User",
        onboardingStatus = onboardingStatus,
    )

    private class FakeAuthRepository(
        private val loginResult: ApiResult<LoginOutcome> = ApiResult.Failure(ApiError("UNSET", "unset")),
        private val loginDeferred: CompletableDeferred<ApiResult<LoginOutcome>>? = null,
        private val mfaResult: ApiResult<AuthTokenDto> = ApiResult.Failure(ApiError("UNSET", "unset")),
        private val requestSignupOtpResult: ApiResult<OtpRequestedDto> = ApiResult.Success(OtpRequestedDto(otp = "654321")),
        private val requestResetOtpResult: ApiResult<OtpRequestedDto> = ApiResult.Success(OtpRequestedDto()),
        private val verifyResetOtpResult: ApiResult<OtpVerifiedDto> = ApiResult.Success(
            OtpVerifiedDto(email = "user@example.com", nextStep = "reset_password", resetToken = "ticket-default"),
        ),
        private val resetPasswordResult: ApiResult<LoginOutcome> = ApiResult.Failure(ApiError("UNSET", "unset")),
        private val restoreResult: ApiResult<Unit> = ApiResult.Success(Unit),
        private val loginAfterRestore: ApiResult<LoginOutcome> = ApiResult.Failure(ApiError("UNSET", "unset")),
    ) : AuthRepository {
        var loginCalls = 0
        val googleLogins = mutableListOf<GoogleIdentity>()
        var restoredWith: String? = null
        var lastResetToken: String? = null

        override suspend fun login(identifier: String, password: String): ApiResult<LoginOutcome> {
            loginCalls++
            if (restoredWith != null) return loginAfterRestore
            return loginDeferred?.await() ?: loginResult
        }

        override suspend fun loginWithGoogle(identity: GoogleIdentity): ApiResult<LoginOutcome> {
            googleLogins += identity
            return if (restoredWith != null) loginAfterRestore else loginResult
        }

        override suspend fun verifyMfa(challengeId: String, code: String): ApiResult<AuthTokenDto> = mfaResult
        override suspend fun requestSignupOtp(email: String, name: String, username: String, password: String) =
            requestSignupOtpResult

        override suspend fun verifySignupOtp(email: String, code: String) = mfaResult
        override suspend fun requestResetOtp(email: String) = requestResetOtpResult
        override suspend fun verifyResetOtp(email: String, code: String) = verifyResetOtpResult

        override suspend fun resetPassword(
            email: String,
            newPassword: String,
            resetToken: String,
        ): ApiResult<LoginOutcome> {
            lastResetToken = resetToken
            return resetPasswordResult
        }
        override suspend fun restoreAccount(ticket: String): ApiResult<Unit> {
            if (restoreResult is ApiResult.Success) restoredWith = ticket
            return restoreResult
        }
        override suspend fun checkEmailAvailable(email: String) = ApiResult.Success(true)
        override suspend fun checkUsernameAvailable(username: String) = ApiResult.Success(true)
        override suspend fun logout() = Unit
    }
}
