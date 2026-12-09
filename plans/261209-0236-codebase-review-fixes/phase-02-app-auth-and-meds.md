---
phase: 2
title: "App auth and medication fixes"
status: in-progress
priority: P1
effort: "3h"
dependencies: [3]
---

# Phase 2: App auth and medication fixes

## Goal
The app follows the new reset-password contract (ticket and MFA challenge), a refresh can never resurrect a signed-out session, dose alarms are exact on Android 12, and an offline snooze keeps the time the user chose.

Findings: #2 and #6 (app side), #11, #12, #20 from [the review report](../reports/261209-0830-code-review-codebase-ultra.md).

Depends on Phase 3 only for contract C1/C2 in [plan.md](./plan.md). The contract is fixed in the plan, so this phase can be written in parallel and run against Phase 3's backend at the end.

## File ownership
Paths under `app/src/main/java/vn/uit/healthos/` and `app/src/test/java/vn/uit/healthos/`.
- Modify: `feature/auth/AuthApi.kt`, `feature/auth/AuthRepository.kt`, `feature/auth/AuthViewModel.kt`, `feature/auth/AuthGraph.kt` (only if the reset flow needs to reach `MfaDestination`)
- Modify: `core/network/TokenAuthenticator.kt`, `core/data/session/TokenStore.kt`, `core/data/session/EncryptedTokenStore.kt`
- Modify: `feature/meds/DoseAlarmScheduler.kt`, `feature/meds/DoseOutboxHandler.kt`, `feature/meds/DoseActionReceiver.kt`, `feature/meds/MedsApi.kt`, `feature/meds/MedsRepository.kt` (snooze call site only), `app/src/main/AndroidManifest.xml` (one permission line)
- Tests: extend `core/network/TokenAuthenticatorTest.kt`, `feature/meds/DoseActionOutboxTest.kt`, `feature/auth/AuthViewModelTest.kt`

## Tasks & Steps

### 1. Reset password with a ticket and MFA (#2, #6; contract C1, C2)
1. `OtpVerifiedDto` gains `@SerialName("reset_token") val resetToken: String? = null`. `ResetPasswordBody` gains `@SerialName("reset_token") val resetToken: String`.
2. `AuthViewModel` keeps the ticket from `verifyResetOtp` in UI state (memory only, never persisted) and passes it to `repository.resetPassword(email, newPassword, resetToken)`.
3. `api.resetPassword` returns `DataEnvelope<JsonElement>`. `AuthRepository.resetPassword` decodes it like `login()` does into `LoginOutcome`: `SignedIn` persists the token; `MfaRequired` routes to the existing MFA screen (`MfaDestination`), which already completes with `/auth/login/mfa`.
4. A 400 `RESET_TOKEN_INVALID` (expired ticket) shows the existing "verify OTP again" state.

### 2. Refresh never restores a cleared session (#12)
1. Add `suspend fun replaceIfCurrent(expectedRefreshToken: String, next: SessionTokens): Boolean` to `TokenStore`. `EncryptedTokenStore` implements it, and `save()` and `clear()`, under one `Mutex`, so a compare-and-set cannot interleave with sign-out or sign-in.
2. `TokenAuthenticator` calls `replaceIfCurrent(refreshToken, next)` instead of `save(next)`. When it returns false (session cleared or replaced meanwhile), return null so the request is not retried with tokens of a session that no longer exists.
3. <!-- Red Team: expire() clears a newer session --> Add `clearIfCurrent(expectedRefreshToken): Boolean` under the same `Mutex`. `expire()` calls it and calls `notifyExpired()` only when it returns true, so a 401 for an old refresh token never signs out a session that replaced it.
4. Test with a fake `TokenStore` (`InMemoryTokenStore` in `TokenAuthenticatorTest.kt` implements both new methods): clear during refresh, then the refresh result is discarded; a different user signed in during refresh keeps their tokens on both the success and the 401 branch.

### 3. Exact dose alarms on Android 12/12L (#11)
1. Manifest: add `<uses-permission android:name="android.permission.SCHEDULE_EXACT_ALARM" android:maxSdkVersion="32" />` next to `USE_EXACT_ALARM`.
2. <!-- Red Team: banner is beyond the request --> `DoseAlarmScheduler`: on API 31-32, check `alarmManager.canScheduleExactAlarms()` before an exact call; when it is false, use the existing inexact fallback instead of throwing. No new UI.

### 4. Offline snooze keeps the chosen time (#20)
1. `DoseActionOutboxPayload` gains `snoozeUntilMs: Long? = null` (defaulted, so queued payloads still decode). `MedsRepository` writes the `triggerAt` returned by `alarmScheduler.scheduleSnooze` into it.
2. `MedsApi.ReminderSnoozeBody` gains `val until: String? = null` and makes `minutes` nullable. `DoseSnoozeOutboxHandler` sends `until` (ISO 8601 UTC) when `snoozeUntilMs` is set, else `minutes` as today. The backend already accepts either (`server/backend/app/schemas/reminders.py:67-72`).
3. Extend `DoseActionOutboxTest.kt`: a payload with `snoozeUntilMs` produces a body with `until` and no `minutes`; an old payload still sends `minutes`.

## Verification
- `.\gradlew :app:testDebugUnitTest --tests "vn.uit.healthos.core.network.*" --tests "vn.uit.healthos.feature.meds.*" --tests "vn.uit.healthos.feature.auth.*"` passes.
- `.\gradlew :app:lintDebug` passes (the manifest permission is the API 31-32 one only).
- Against the Phase 3 backend: reset password end to end on the emulator with an MFA-off account (signs in) and an MFA-on account (MFA screen appears).

## Success criteria
- [x] Reset password sends the ticket, and an MFA-on account must pass TOTP after a reset.
- [x] A refresh that finishes after sign-out does not sign the user back in, and a 401 for an old token does not sign out a newer session.
- [x] On API 31-32 the app declares the exact-alarm permission and falls back to an inexact alarm when it is revoked, without crashing.
- [x] An offline snooze is stored on the server at the time the phone chose.

## Risk assessment
- The reset contract change needs Phase 3 deployed at the same time; an old app against the new backend fails reset with 422. Acceptable: the demo uses one build and one backend.
- `replaceIfCurrent` changes a core session class; run the full `testDebugUnitTest` before merging.
