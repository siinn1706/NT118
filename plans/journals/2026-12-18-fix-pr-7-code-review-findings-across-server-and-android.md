---
title: Fix PR 7 code review findings across server and Android
date: 2026-12-18
summary: "Resolved all 24 security, lifecycle, timezone, boot-count, and sync findings from PR 7 review"
---

# Fix PR 7 code review findings across server and Android

## What happened

A thorough adversarial code review of PR #7 surfaced 24 concrete issues across the backend, infrastructure tests, and Android client: 9 blocking security, session-lifecycle, concurrency, and timezone bugs alongside 15 reliability, UX, and test-coverage defects. All 24 fixes and their regression tests were implemented across 34 modified files and 5 new Android unit test suites, then independently verified green across unit, contract, lint, and R8 benchmark/release builds.

## Root causes and repairs

### 1. Server and infrastructure (`server/`)
- **Blocking S3 proxy reads**: `get_meal_image` (`server/backend/app/api/v1/endpoints/meals.py`), `get_user_avatar` (`server/backend/app/api/v1/endpoints/users.py`), and `download_report_pdf` (`server/backend/app/api/v1/endpoints/reports.py`) called synchronous `boto3` storage helpers directly on the FastAPI event loop; wrapped `read_object_with_meta` calls in `asyncio.to_thread`.
- **Meal creation post-enqueue commit race**: `create_meal` (`server/backend/app/api/v1/endpoints/meals.py`) now marks the initial row committed before the `PENDING -> PROCESSING` transition, catches/rolls back post-enqueue update errors cleanly, and returns a prebuilt fallback response instead of triggering orphan image deletion or 500s after Celery enqueue succeeded.
- **Timezone validation & compare bounds**: `_resolve_tz` (`server/backend/app/services/dashboard.py`) now catches `ValueError` in addition to `ZoneInfoNotFoundError` for malformed IANA strings (such as null bytes or traversal characters) and falls back to UTC; `compare_metrics_endpoint` (`server/backend/app/api/v1/endpoints/health_metrics.py`) now enforces `2 <= len(metric_types) <= 4` with `422 VALIDATION_ERROR`.
- **Case-sensitive OTP lookup & cleanup**: Normalized email addresses with `.strip().lower()` in `cleanup_expired_otps`, `get_latest_active_otp`, `create_otp_audit_record` (`server/backend/app/services/otp.py`), and `soft_delete_account` (`server/backend/app/api/v1/endpoints/users.py`).
- **Mobile env render test coverage**: Added canonical `EXPO_PUBLIC_API_URL` and `EXPO_PUBLIC_WS_URL` assertions to local emulator blanking and LAN override tests in `server/infra/scripts/render-env.test.mjs`.

### 2. Android security, App Lock, and session lifecycle (`app/`)
- **Medication label OCR camera & cache lifecycle**: Hardened `MedLabelScanSheet` (`MedLabelScanSheet.kt`) with App Lock overlay suppression while scanning, busy-state dismiss guards, and disposed camera protection; wired `MedOcrCleanupModule.onSessionEnded()` (`MedLabelScanner.kt`) so cached OCR temp images are purged when a session ends.
- **Emergency Card App Lock bypass**: Updated `EmergencyCardActivity` to observe `appLockManager.isLocked` continuously and re-check lock state on warm resume so returning to a locked session cannot expose private details.
- **MainActivity sign-out & widget intent hygiene**: Cleared launch/session state on sign-out and token expiration in `MainActivity.kt` and made widget deep-link intent extras mutually exclusive to prevent stale routing flags from leaking across launches.
- **Multi-user cache & PDF export isolation**: Guarded `MedsRepository` in-memory/local cache reads and writes with `TokenStore` owner checks inside `cacheMutex`; updated `HealthReportPdfExporter` with `TokenStore` validation and a `cleanupEpoch` generation guard under `cleanupMutex` to stop stale exports from writing after session teardown; constrained `patientName` max-width wrapping in `LocalClinicalPdfRenderer` to prevent header overflow.
- **Shared image ingestion, auth ordering, chat media, and SOS channel checks**: Added coroutine cancellation cleanup and orphan cache sweeps in `ShareTargetActivity` and `IncomingSharedImage`; fixed `AuthRepository` to complete onboarding state transitions before `signIn` completes; configured `ChatScreen` to load attachments through the authenticated Coil `ImageLoader`; verified `SosNotifications` channel/alert readiness in `SafetyScreen`.

### 3. Android sync, timezone, step counter, and Health Connect (`app/`)
- **Health Connect synchronization & sign-out races**: Serialized `HealthConnectHub` link, sync, `clear()`, `setLinked()`, and `onSessionEnded()` operations with `syncMutex` and a monotonic `linkGeneration` token; propagated heart-rate read failures without advancing sync high-water timestamps so failed windows are retried instead of silently skipped.
- **Dashboard timezone & hydration atomicity**: Passed the device IANA `tzid` query parameter through `DashboardApi` and `HomeRepository`, added a pre/post outbox hydration baseline TOCTOU guard in `HomeRepository`, and wrapped `HydrationRepository` local updates inside Room `withTransaction` blocks for atomic consistency.
- **Monotonic boot-count & midnight step rollover**: Persisted `Settings.Global.BOOT_COUNT` in `DailyStepEntity` and `StepCounterRepository` to distinguish true reboots from sensor hiccups, and preserved merged Health Connect steps across midnight day rollovers.

## Verification receipts

- **Android (`app/`)**:
  - `:app:testDebugUnitTest --rerun`: **817/817 passed** across **119 suites** (0 failures, 0 errors, 0 skipped).
  - `:app:lintDebug`: **0 errors** (0 new warnings in touched lines).
  - `:app:assembleBenchmark :app:assembleNonMinifiedRelease` (`minifyBenchmarkWithR8`, `lintVitalBenchmark`): **BUILD SUCCESSFUL**.
- **Server & Infra (`server/`)**:
  - `server/backend` pytest (`test_phase01_hardening.py`, `contracts/`, OTP, health metrics analytics, reports trends, user profile patch, account deletion): **123/123 passed** (0 failures, 0 errors).
  - `server/services/ai-worker`: **107/107 passed**.
  - `server/services/notification`: **6/6 passed**.
  - `node --test server/infra/scripts/render-env.test.mjs`: **28/28 passed**.

## Decision and next steps

- Split fixes into clean scoped commits (`server/`, `app/`, and this journal entry) after secret-scanning each staged diff, then push to `feat/healthos-hardening-and-mobile-upgrades` to update PR #7.
- AgentWiki publish skipped; local journal under `plans/journals/` remains the historical work record.

> Historical work record — not durable authority. Prefer docs/specs/ADRs for current decisions.
