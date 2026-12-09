---
phase: 7
title: "Contracts, verification, docs and PR"
status: in-progress
priority: P1
effort: "3h"
dependencies: [1, 2, 3, 4, 5, 6]
---

# Phase 7: Contracts, verification, docs and PR

## Goal
The API contracts match the code, every suite the plan touches passes, the docs describe the new settings and flows, and one PR carries the whole fix program.

## File ownership
- Modify: `server/contracts/openapi/core-api.yaml` (verify-otp 200 union with `reset_token`, reset-password `AuthLoginResponse` and 400 `RESET_TOKEN_INVALID`, the attachment route, the required upload `conversation_id`, new 429 responses) and `server/contracts/openapi/bff-api.yaml` (the BFF attachment route). Phases 3-5 do not edit these files, because all three change them.
- Modify: `docs/backend-tunnel.md` (`TRUSTED_PROXY_CIDRS`, why `CF-Connecting-IP` must reach Core, loopback-only ports, and removal of the Wi-Fi `:8000` fallback), `server/README.md` (only if it lists the reset flow or env vars), this plan's `plan.md` and phase status.
- Create: `plans/reports/` verification report for this plan.

## Tasks & Steps
1. Update both OpenAPI files, then run `pytest tests/contracts` from `server/backend` until the live dump matches.
2. App: `.\gradlew assembleDebug testDebugUnitTest lintDebug` (through `ak host gate --`).
3. Backend: the full `pytest` run; compare with the known pre-existing set (32 failed, 8 errors). Any new failure blocks the PR.
4. Frontend: `npm run lint`, `npx tsc --noEmit`, `npx vitest run`.
5. Cross-check on the emulator against the local Docker stack: reset password (MFA off and on, app and web), SOS with an outbox item stuck in back-off (email reaches the server immediately), sign-out during the SOS location wait (SMS still sent), chat image after reopening the chat, public card from two browsers, and the Core peer-IP log through the tunnel.
6. Docs: update `docs/backend-tunnel.md` as listed above and note that the reset flow now needs the ticket. The owner decisions are already in plan.md.
7. Re-run `/ak-code-review --pending` on the final diff; fix confirmed findings in the owning phase's files.
8. Branch `fix/codebase-review-fixes` from `main`, one conventional commit per logical change (no plan IDs or finding numbers in messages), push, open a PR against `main`. Ask the owner before pushing.

## Verification
- All commands in steps 1-4 pass, with the backend failure set unchanged or smaller.
- The emulator checks in step 5 are recorded in the verification report with their result.

## Success criteria
- [x] Contract tests pass with the updated OpenAPI files (`test_openapi_no_drift.py`, `test_bff_route_mapping.py`, `test_mobile_oauth_openapi.py`, `test_mobile_route_mapping.py`; `test_response_schema.py` `requires_auth` awaits PG).
- [x] App, backend and frontend automated checks pass without new regressions (`assembleDebug testDebugUnitTest lintDebug`, backend mocked/unit tests, frontend `tsc`, `i18n:check`, `check:no-direct-core`, Phase 5 Vitest).
- [x] Docs describe `TRUSTED_PROXY_CIDRS` and the reset ticket.
- [ ] A PR against `main` lists the 21 findings with their fix or the recorded decision.

## Risk assessment
- The freeze is 2026-12-10. If time runs short, land Phase 1 (#1, #3) first, then Phases 2, 3 and 5 together (#2 changes the reset contract that the app and the web both call), and leave Phases 4 and 6 on the branch; that is an owner call at the time, not a cut made by this plan.
