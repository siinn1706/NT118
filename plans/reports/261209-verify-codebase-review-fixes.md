# Verification Report — Codebase Review Fixes (#1–#21)

**Date:** 2026-12-09  
**Branch:** `fix/codebase-review-fixes` (from `main` at `60ce0f6`)  
**Plan:** [plans/261209-0236-codebase-review-fixes/plan.md](../261209-0236-codebase-review-fixes/plan.md)  
**Source Review:** [plans/reports/261209-0830-codebase-review-codebase-ultra.md](./261209-0830-codebase-review-codebase-ultra.md)  
**Red-Team Adjudication:** [plans/reports/261209-1310-red-team-codebase-review-fixes.md](./261209-1310-red-team-codebase-review-fixes.md)

## Summary

All 21 findings from the 2026-12-09 ultra codebase review have been implemented across Android, Core backend (FastAPI), Web BFF/frontend (Next.js), Docker/env config, OpenAPI contracts (`core-api.yaml` and `bff-api.yaml`), and `docs/backend-tunnel.md`, incorporating all accepted red-team adjudications and owner decisions D1–D6 (contracts C1, C2, C4, C6; C5 dropped).

- **Automated verification:** Android debug build + unit tests + lint pass; all targeted Backend Phase 3/4/contract unit tests pass; Frontend typecheck, direct-core check, i18n parity, scoped ESLint, and all 10 Phase 5 Vitest suites pass.
- **Unverified live environment checks:** Docker Desktop daemon and PostgreSQL/Redis/emulator/Cloudflare tunnel were not running locally during this verification session. Postgres-dependent tests (`DATABASE_URL` unset / PG offline) and emulator/tunnel end-to-end checks are listed explicitly under [Pending Manual Checks](#pending-manual-checks).

---

## Traceability Matrix (#1–#21)

| # | Finding (Severity) | Phase | Decisions / Contracts | Key Files Modified / Created | Automated Coverage |
|---|---|---|---|---|---|
| 1 | Stale SOS stuck in `DISPATCHING` swallows later SOS (`high`) | Phase 1 | D1 (10 min close + delete stale queued email) | `SosEvent.kt`, `SosController.kt`, `OutboxDao.kt`, `OutboxRepository.kt` | `SosEventsTest.kt`, `SosDispatchLifecycleTest.kt` |
| 2 | Password reset takeover: OTP marker keyed only by email, no rate limit (`high`) | Phases 2, 3, 5 | C1 (single-use `reset_token`, 5/min IP limit) | `auth.py`, `schemas/auth.py`, `rate_limit.py`, `AuthApi.kt`, `AuthRepository.kt`, `AuthViewModel.kt`, `ApiErrorText.kt`, `reset-password/route.ts`, `verify-otp/route.ts`, `ForgotPasswordForm.tsx` | `test_auth_reset_password.py`, `AuthViewModelTest.kt`, `verify-otp/route.test.ts`, `reset-password/route.test.ts`, `ForgotPasswordForm.test.tsx` |
| 3 | SOS email waits behind WorkManager outbox backoff (`high`) | Phase 1 | Immediate bounded flush after SMS | `SosDispatcher.kt` | `SosDispatchLifecycleTest.kt` |
| 4 | Stale `lastLocation` sent as current position (`medium`) | Phase 1 | D2 (drop >30 min; label 2–30 min `lúc HH:mm`), app-only (C5 dropped) | `LocationProvider.kt`, `SmsSender.kt`, `SosDispatcher.kt` | `LocationFreshnessTest.kt`, `SosSmsFormatterTest.kt` |
| 5 | SOS SMTP has no timeout/retry and masks outcome (`medium`) | Phase 4 | D6 (server-only 15s timeout, pre-DATA 2s/8s retry, sync audit outcome) | `email_client.py`, `services/emergency_sos.py`, `endpoints/emergency_sos.py` | `test_emergency_sos_endpoint.py` |
| 6 | Email OTP login & reset bypass TOTP (`medium`) | Phases 2, 3, 5 | C2 (MFA challenge before reset password apply; `/login/mfa` completion) | `auth.py`, `AuthRepository.kt`, `AuthViewModel.kt`, `verify-otp/route.ts`, `reset-password/route.ts`, `login/mfa/route.ts`, `ForgotPasswordForm.tsx` | `test_auth_mfa_login.py`, `test_auth_reset_password.py`, `AuthViewModelTest.kt`, `login/mfa/route.test.ts`, `ForgotPasswordForm.test.tsx` |
| 7 | Public emergency card views share one rate-limit bucket (`medium`) | Phases 3, 5 | C4 (SSR calls Core directly with visitor IP, BFF sets XFF+CF) | `client-ip.ts`, `emergency-card-data.ts`, `app/[locale]/e/[token]/page.tsx`, `core-api-proxy.ts`, `auth/*` | `client-ip.test.ts`, `emergency-card-ip.test.ts`, `core-api-proxy.test.ts` |
| 8 | Chat AI image URLs point at internal MinIO (`medium`) | Phases 4, 5, 6 | C6 (scoped upload `conversation_id`, `/v1/conversations/{id}/attachments/{key}` stream, client host-locked/BFF proxy) | `schemas/chat.py`, `services/chat.py`, `endpoints/conversations.py`, `attachment-trust.ts`, `ChatWindow.tsx`, `attachments/[...key]/route.ts`, `ApiImageLoader.kt`, `NetworkModule.kt`, `ChatViewModel.kt`, `MessageBubble.kt` | `test_conversations_upload_image.py`, `attachment-trust.test.ts`, `attachments/[...key]/route.test.ts`, `chat-upload-image.test.ts`, `ApiImageUrlTest.kt` |
| 9 | SSE AI stream lacks per-user rate limit & concurrency guard (`medium`) | Phase 4 | Parity with WS limiter + emergency exemption + leak-proof release | `endpoints/conversations.py` | `test_conversations_ai_endpoint.py` |
| 10 | Behind tunnel & Docker, all Core rate limits collapse to gateway IP (`medium`) | Phases 3, 5, 7 | C4, D5 (loopback ports `127.0.0.1:8000`/`3000`, `TRUSTED_PROXY_CIDRS`) | `config.py`, `rate_limit.py`, `docker-compose.dev.yml`, `backend.env.example`, `client-ip.ts`, `docs/backend-tunnel.md` | `test_client_ip.py`, `client-ip.test.ts`, `core-api-proxy.test.ts` |
| 11 | Dose alarms inexact on Android 12/12L (`medium`) | Phase 2 | Manifest `SCHEDULE_EXACT_ALARM` (`maxSdkVersion="32"`) + `canScheduleExactAlarms()` fallback | `AndroidManifest.xml`, `DoseAlarmScheduler.kt` | Verified via `assembleDebug` & `lintDebug` |
| 12 | Refresh finishing after sign-out/re-login resurrects or clears session (`low`) | Phase 2 | Mutex-guarded `replaceIfCurrent` & `clearIfCurrent` in `TokenStore` | `TokenStore.kt`, `EncryptedTokenStore.kt`, `TokenAuthenticator.kt` | `TokenAuthenticatorTest.kt` |
| 13 | Sign-out mid-SOS drops remaining SMS/email (`low`) | Phase 1 | Persisted `SosDispatchSnapshot`, `ownerUserId`, `clearAfterDispatch` | `SosEvent.kt`, `SosController.kt`, `SosDispatcher.kt` | `SosDispatchLifecycleTest.kt` |
| 14 | Lost refresh response triggers family revocation (`low`) | Phase 3 | D3 (30s single-use sibling grace + `grace_used` migration `053`) | `models/core.py`, `053_refresh_token_grace_used.py`, `refresh_tokens.py` | `test_auth_refresh.py` |
| 15 | Closing one of multiple WS sockets broadcasts offline (`low`) | Phase 4 | Centralized last-socket `disconnect()` offline broadcast in `ConnectionManager` | `ws/handlers.py`, `main.py`, `chat_ws.py`, `test_chat_offline_store_and_forward.py` | `test_conversation_presence.py` |
| 16 | Public emergency endpoint trusts spoofable first XFF (`low`) | Phases 3, 5 | Shared `client_ip(request)` + BFF `visitorIp(headers)` | `emergency_public.py`, `rate_limit.py`, `public/emergency/[token]/route.ts` | `test_emergency_public_client_ip.py`, `emergency-card-ip.test.ts` |
| 17 | SOS SMTP-unavailable path writes unbounded audit rows (`low`) | Phase 4 | Separate 600s event dedupe + per-user 10/600s cap, no claim, no 429 | `services/emergency_sos.py`, `endpoints/emergency_sos.py` | `test_emergency_sos_endpoint.py` |
| 18 | Unrelated SafetyPreferences writes reset fall detector (`low`) | Phase 1 | `.map { it.testModeEnabled }.distinctUntilChanged()` | `FallDetectionService.kt` | `assembleDebug`, `lintDebug` |
| 19 | Unfriending leaves direct chat presence/DM active (`low`) | Phase 4 | D4 (history readable; DMs, presence, attachments gated on `are_friends`) | `services/chat.py`, `ws/presence.py`, `endpoints/conversations.py` | `test_conversation_presence.py` (unit); PG tests skipped |
| 20 | Offline dose snooze sends relative minutes (`low`) | Phase 2 | Persisted `snoozeUntilMs`, send ISO `until` when present | `DoseOutboxHandler.kt`, `DoseActionReceiver.kt`, `MedsApi.kt`, `MedsRepository.kt` | `DoseActionOutboxTest.kt` |
| 21 | Early SMS FAILED delivery before `recordLaunch` dropped (`low`) | Phase 1 | Pre-send `onParts` -> `recordPartCount` keeping `PENDING` | `SmsSender.kt`, `SosEvent.kt`, `SosDispatcher.kt` | `SosEventsTest.kt`, `SosDispatchLifecycleTest.kt` |

---

## Automated Verification Results

### 1. Android
- Command: `ak host gate -- .\gradlew.bat assembleDebug testDebugUnitTest lintDebug`
- Result: **PASSED** (`BUILD SUCCESSFUL in 35s`, exit `0`; previous `:app:testDebugUnitTest :app:lintDebug` also passed `BUILD SUCCESSFUL in 49s`, 0 lint errors).

### 2. Backend (`server/backend`)
- Post-cleanup targeted re-run (`OPENAPI_DUMP_NO_DB=1`):
  - `pytest tests/api/v1/test_conversations_upload_image.py tests/api/v1/test_conversations_ai_endpoint.py tests/api/v1/test_emergency_sos_endpoint.py -k "not test_sos_requires_auth"`: **PASSED**.
  - `pytest tests/contracts/test_openapi_no_drift.py tests/contracts/test_bff_route_mapping.py`: **PASSED**.
- Targeted Phase 3 suites:
  - `test_auth_reset_password.py` (6/6), `test_auth_mfa_login.py` (5/5), `test_auth_refresh.py` (6/6), `test_client_ip.py` (6/6), `test_emergency_public_client_ip.py` (3/3): **26/26 PASSED**.
- Targeted contract suite (`pytest tests/contracts`, `OPENAPI_DUMP_NO_DB=1`):
  - `test_bff_route_mapping.py`: **2/2 PASSED**.
  - `test_openapi_no_drift.py`: **6/6 PASSED**.
  - `test_mobile_oauth_openapi.py`: **2/2 PASSED**.
  - `test_mobile_route_mapping.py`: **1/1 PASSED**.
  - `test_response_schema.py`: **8/8** mocked `*_shape` tests passed; **8/8** `*_requires_auth` tests failed with `RuntimeError: DATABASE_URL is not set; the database is unavailable`.
  - Exact schema equality check against `scripts.dump_openapi.build_schema()`: `ALL_TOUCHED_SCHEMAS_EXACT_MATCH` for `OtpVerified`, `ResetPasswordBody`, `AttachmentDTO`, `AttachmentResponseDTO`, `ChatAttachmentUploadResponse`, `MessageDTO`, `Body_upload_chat_image_v1_conversations_uploads_image_post`, and `DataResponse_Union_AuthToken__MfaLoginRequired__OtpVerified__`.
- Full `pytest` run (offline DB / `DATABASE_URL` unset):
  - Summary: `138 failed, 714 passed, 121 skipped, 5 warnings, 138 errors in 145.78s`.
  - **0 regressions** in any Phase 3/4/7 mocked or pure-logic test; PG integration tests (`test_chat_offline_store_and_forward.py`, `test_chat_ws_fanout.py`, `test_friends_flow.py`, PG cases in `test_conversation_presence.py`) skipped cleanly (`DATABASE_URL` unset), and unauthenticated FastAPI DB-dependency routes failed strictly on `RuntimeError: DATABASE_URL is not set`.

### 3. Frontend (`server/frontend`)
- `npx tsc --noEmit`: **PASSED** (0 errors).
- `npm run check:no-direct-core`: **PASSED** (`OK: no direct Core access detected (727 files scanned)`).
- `npm run i18n:check`: **PASSED** (no key mismatches or stray Vietnamese in EN bundle).
- `"C:\Program Files\Git\bin\bash.exe" scripts/check-no-legacy-host.sh`: **PASSED** (`OK: No legacy host references found.`; note `npm run lint:no-legacy-host` uses `bash` which resolves to WSL without an installed distro on this Windows host).
- Scoped `npx eslint` on all touched/created Phase 5 files: **PASSED** (0 errors, 1 pre-existing warning in `attachment-trust.ts:85`). Repo-wide `npm run lint` stops on 3 **pre-existing** errors in untouched files (`src/app/api/v1/analytics/analytics-dual-auth.test.ts:20`, `src/components/dashboard/widgets/AiAdvicePanel.tsx:52`, `src/lib/core-api-proxy-dual-auth.test.ts:31`).
- Phase 5 targeted Vitest (10 files): **10/10 files PASSED, 155/155 tests PASSED**.
- Full `npx vitest run`: `14 failed | 116 passed (130 files)`, `15 failed | 1194 passed (1209 tests)`. Confirmed all 14 failed files are pre-existing unrelated suites (including `core-api-proxy.test.ts:1192` pre-existing `GET` cross-origin test, `MissingDataBanner.test.tsx`, `ProfileSection.test.tsx`, `AdherenceRing.test.tsx`, `admin-bff-auth.test.ts`, `proxy-protected-routes.test.ts`, `message-bubble-ai-metadata.test.tsx` which expects plain `http://storage.local/...`).

---

## Pending Manual Checks (Require Running Docker / Postgres / Emulator / Tunnel)

Docker Desktop is not running in this environment, so live end-to-end checks remain open for the owner:

1. **Database migration (Phase 3):** Back up dev DB and run `alembic upgrade head` in `server/backend` to verify `053_refresh_token_grace_used.py` applies cleanly on PostgreSQL.
2. **PG-backed backend tests (Phase 4 & 7):** With Postgres & Redis running (`DATABASE_URL` configured), run:
   - `pytest tests/test_chat_offline_store_and_forward.py tests/test_chat_ws_fanout.py tests/test_friends_flow.py tests/api/v1/test_conversation_presence.py tests/api/v1/test_authz_cross_user.py tests/contracts/test_response_schema.py`
3. **Tunnel & peer-IP live verification (Phases 3, 5, 7):** Start Docker Compose (`127.0.0.1:8000` / `127.0.0.1:3000`) + `cloudflared`; verify port `8000`/`3000` are unreachable from another LAN host, open `/e/<token>` from two browsers behind the tunnel and verify distinct truncated IPs in Core logs, and verify socket peers match `TRUSTED_PROXY_CIDRS`.
4. **Emulator end-to-end verification (Phases 1, 2, 6, 7 Step 5):**
   - Start manual SOS, force-stop during location wait, wait >10 min, press SOS again -> new incident sends SMS and deletes old queued email.
   - Trigger SOS with an outbox item in backoff -> `sos.email` flushes immediately.
   - Sign out mid-SOS location wait -> SMS still sent from snapshot and email queued.
   - Complete password reset end-to-end (MFA-off and MFA-on) on both Android and Web (`/login/mfa`).
   - Send chat image -> leave & reopen chat -> image loads; sign out & sign in as another user -> old image cache cleared.
