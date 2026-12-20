---
title: Post-ultra-review remediation implemented across server and Android
date: 2026-12-20
summary: All 7 phases of the post-ultra-review remediation plan were implemented in two parallel tracks, reviewed independently, and verified on Windows; device checks and DB-backed suites remain.
---

# Post-ultra-review remediation implemented across server and Android

## What happened

- Ran `/ak-cook plans/261219-1806-post-ultra-review-remediation/plan.md --auto` in two file-disjoint tracks: server/infra/BFF/ai-worker (phases 1–3 plus the phase 7 server items) and Android (the phase 1 exporter, the phase 2 NFC policy, phases 4–6, and the phase 7 app items).
- The uncommitted working tree now spans 129 tracked files (+5361/−927) and 42 untracked paths. That count includes the earlier launcher icon and theme work, which was left untouched.
- An independent code review found no critical or high issues. It found one medium issue (the OTP attempt cap could be raced) and four low issues: a restore-ticket single-use race, a `LOGIN_SUCCESS` audit row written for a refused pending-deletion login, popup blocking on the prescription "view" button, and IPv4-compatible IPv6 literals passing the NFC policy. All five were fixed, each with a regression test.
- The Android contract test `test_mobile_route_mapping.py` now scans the real Kotlin sources. It finds 77 call sites (76 Retrofit annotations plus the OkHttp SSE stream), all present in `core-api.yaml`.
- Docs updated: `docs/backend-tunnel.md` and `docs/demo-script.md` (including a Pixel 8 real-device checklist), and `server/README*.md` no longer mention the removed queue-worker profile.

## Verification

- Android: `assembleDebug testDebugUnitTest lintDebug :app:assembleBenchmark :app:assembleNonMinifiedRelease` passed (BUILD SUCCESSFUL).
- Backend, without Postgres or Redis:
  - The targeted suites, the WS tests and the contract tests pass. The review-fix tests passed 95 of 95.
  - The full-suite failures are the same set as HEAD, apart from tests that now pass.
- Other checks:
  - ai-worker: 115 passed.
  - `render-env` and `check-env-examples`: 37 passed.
  - Frontend: `tsc --noEmit` is clean. Vitest has 14 failures in 7 files. One is the cross-origin GET test in `core-api-proxy`, which already failed at HEAD. The other six files have no changes in this work.

## Open items

- Real-device checks on a Pixel 8 or dual-SIM phone: the camera PPG thresholds and focus lock, dual-SIM SOS retry, NFC tag-lost handling and the write lock, Back after leaving the SOS screen with the app lock on, and share rotation.
- DB- and Redis-backed pytest suites need a live stack.
- No client UI exists for the restore ticket yet, including the path for OAuth-only accounts with MFA (`restore_requires_mfa`).
- `nextAlarmClock` only returns the next alarm, so if a HealthOS meds alarm comes first, the coach cannot see the real wake alarm behind it.
- Pre-existing frontend test failures and the `check:no-direct-core` hit in `lib/oauth/session-helpers.ts`.
