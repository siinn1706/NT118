---
title: "Codebase review fixes"
description: "Fix all 21 findings kept by the 2026-12-09 ultra codebase review: SOS reliability, password reset takeover, auth and rate-limit hardening, chat images and presence."
status: in-progress
priority: P1
effort: "32h"
branch: fix/codebase-review-fixes
tags: [bugfix, critical, android, backend, frontend, auth, safety]
blockedBy: []
blocks: []
created: 2026-12-09
---

# Codebase review fixes

## Overview

Fix all 21 findings kept by the [2026-12-09 ultra codebase review](../reports/261209-0830-code-review-codebase-ultra.md): 3 high, 8 medium and 10 low. Scope is held as requested; nothing is cut. Phases 1-6 own disjoint files and can run in parallel; Phase 7 updates the shared OpenAPI contracts and runs every check.

Freeze is 2026-12-10 and the demo is 2026-12-12. The high findings are #1 and #3 (Phase 1) and #2 (Phases 3, 2 and 5).

## Phases

| # | Phase | Findings | Status |
|---|-------|----------|--------|
| 1 | [App SOS path](./phase-01-app-sos-path.md) | #1, #3, #4, #13, #18, #21 | Code + unit tests done (device pending) |
| 2 | [App auth and medication fixes](./phase-02-app-auth-and-meds.md) | #2, #6 (app), #11, #12, #20 | Code + unit tests done (emulator E2E pending) |
| 3 | [Backend auth and client IP](./phase-03-backend-auth-and-client-ip.md) | #2, #6, #7 (Core), #10, #14, #16 | Code + unit tests done (DB migration & tunnel pending) |
| 4 | [Backend SOS email and chat](./phase-04-backend-sos-email-and-chat.md) | #5, #8, #9, #15, #17, #19 | Code + mocked tests done (PG tests pending) |
| 5 | [Web frontend](./phase-05-web-frontend.md) | #7, #10 (web), #2/#6 (web), #8 (web) | Code + unit tests done (tunnel manual pending) |
| 6 | [App chat images](./phase-06-app-chat-images.md) | #8 (app) | Code + unit tests done (emulator pending) |
| 7 | [Contracts, verification, docs and PR](./phase-07-verification-docs-and-pr.md) | all | Contracts/docs/suites done (live E2E & PR pending) |

Phases 2, 5 and 6 code against the contracts below and are checked against Phases 3 and 4 at the end. Phase 7 runs last.

## Shared contracts

- **C1 reset ticket:** `POST /v1/auth/verify-otp` with `purpose=reset_password` returns `data.reset_token` (single use, 5 min). `POST /v1/auth/reset-password` requires `{email, new_password, reset_token}`; a missing, reused or other-email ticket gets 400 `RESET_TOKEN_INVALID`. The endpoint is rate limited per IP. `verify-otp` keeps its per-purpose answers and documents them as a union.
- **C2 MFA after OTP:** `verify-otp` (`purpose=login`) and `reset-password` return the same `MfaLoginRequired` shape as `/v1/auth/login` when the user has TOTP on; it is completed with `/v1/auth/login/mfa`. For a reset, the new password is applied only when that MFA step succeeds.
- **C4 client IP:** Core and the frontend publish their ports on `127.0.0.1` only. Core trusts `CF-Connecting-IP` / `X-Forwarded-For` only from peers in `TRUSTED_PROXY_CIDRS`; every BFF call to Core sets both headers to the visitor IP it resolved and never copies inbound ones.
- **C5 (dropped in validation):** the SOS request is unchanged; the location age is handled in the app only.
- **C6 chat attachments:** clients send `https` URLs or nothing; Core returns `url` as `/v1/conversations/{conversation_id}/attachments/{key}` for any `chat-images/` key, served to current members only, authorised from the key itself. Uploads require `conversation_id`. `id` stays the storage key.

## Owner decisions (confirmed in validation, 2026-12-09)

- **D1:** an SOS stuck mid-send for more than 10 min is closed, not resent, and its queued email is deleted.
- **D2:** a last-known location older than 30 min is not sent; a 2-30 min old one is sent with its time in the SMS.
- **D3:** a refresh token replayed within 30 s of its rotation, once and from the same user agent, gets a sibling token without revoking the successor; anything else revokes the family.
- **D4 (changed twice):** unfriending leaves the direct chat's acceptance alone and stamps the chat with `friendship_ended_at`. From then on sending, presence and attachments in that chat require the two users to be friends again; history stays readable. Users who were never friends keep the stranger-request flow and its acceptance rules (owner decision after the pre-commit review, 2026-12-09).
- **D5:** Core (8000) and the frontend (3000) are published on loopback only; phones use the tunnel, and the Wi-Fi fallback on port 8000 is dropped.
- **D6:** #5 is fixed on the server only (timeout, safe retry, real outcome in log and audit); the app keeps showing "email queued".

## Success criteria

- [x] Every finding #1-#21 is fixed as its phase describes, or its decision is recorded here.
- [x] `.\gradlew assembleDebug testDebugUnitTest lintDebug` passes.
- [x] Backend `pytest` has no regressions in touched/mocked suites (`tests/contracts` OpenAPI/BFF mapping pass; live DB suites await Postgres).
- [x] Frontend `tsc --noEmit`, `check:no-direct-core`, `i18n:check`, and Phase 5 `vitest` suites pass (full Vitest has only pre-existing unrelated failures).
- [ ] One PR against `main`, opened by the owner after review.

## Out of scope

- OAuth sign-in (`/v1/auth/token`, mobile OAuth redeem) issues tokens without TOTP and links accounts by email. It is a separate bypass found by the red team, outside the 21 findings; follow-up.
- The web `LoginForm` cannot finish TOTP for a normal password login (the BFF returns 502 for `mfa_required`). It predates this plan; follow-up. The reset form in Phase 5 completes TOTP on its own.
- `services/audit.py` and `services/emergency_profile.py` parse `X-Forwarded-For` on their own; they log IPs but do not rate limit, so they are left as they are.

- Meal photos use the same internal storage URLs as chat did; the review did not report them, so they are not changed here.
- Emergency-contact email double opt-in and friend blocking stay out of scope, as recorded in the 2026-12-08 plan.

## Red Team Review

### Session — 2026-12-09
**Findings:** 15 after deduplication of 38 raw (14 accepted, 1 partly accepted; the OAuth part of finding 11 rejected as out of scope)
**Severity breakdown:** 1 Critical, 9 High, 5 Medium
**Adjudication:** [red-team report](../reports/261209-1310-red-team-codebase-review-fixes.md)

| # | Finding | Severity | Disposition | Applied To |
|---|---------|----------|-------------|------------|
| 1 | Relative attachment URL fails `AttachmentDTO`; planted foreign keys; upload without conversation; `//v1` join | Critical | Accept | C6, Phases 4, 5, 6 |
| 2 | Sign-out during SOS still sends zero SMS; in-memory keep flag; no event owner | High | Accept | Phase 1 |
| 3 | Recording QUEUED before the send can lose an SMS | High | Accept | Phase 1 |
| 4 | SOS email outcome overwrite breaks replays; sync deliver; duplicate retries; unavailable path claims and shares the burst slot | High | Accept | Phase 4 |
| 5 | Trusting the Docker range lets LAN clients spoof the IP header | High | Accept (owner chose loopback ports) | C4, Phase 3, Phase 7 |
| 6 | BFF does not forward the visitor IP, copies client headers, card page loops through Cloudflare | High | Accept | Phase 5 |
| 7 | Web reset sends MFA users to a login that cannot finish TOTP; reset BFF returns raw tokens | High | Accept | Phase 5 |
| 8 | `verify-otp` response model change breaks reset and delete OTP | High | Accept | Phase 3 |
| 9 | SSE concurrency slot leaks on early raises; emergency not exempt | High | Accept | Phase 4 |
| 10 | Unfriend demotion is undone by `/accept`, hides history, not restored on re-friend | High | Accept (owner changed D4) | D4, Phase 4 |
| 11 | Reset changes the password before MFA; OAuth skips TOTP | Medium | Accept reset part; reject OAuth part (out of scope) | C2, Phase 3 |
| 12 | `expire()` clears a newer session; grace replay revokes the successor; no clock helper | Medium | Accept | Phases 2, 3 |
| 13 | Immediate flush delays the contact-refresh SMS, is unbounded, sends stale emails first | Medium | Accept | Phase 1 |
| 14 | Presence: `send_to_ws` drops the last socket without an offline broadcast | Medium | Accept | Phase 4 |
| 15 | Scope beyond #4 and #11 | Medium | Partly accept (banner dropped; #4 made app-only in validation) | Phases 1, 2, 4, 7 |

## Validation Log

### Session 1 — 2026-12-09
**Trigger:** red-team gate and the open owner decisions D1-D4 of the parallel plan
**Questions asked:** 7

#### Questions & Answers

1. **[Scope]** How should the 15 red-team findings be applied?
   - Options: Apply all (Recommended) | Review each | Reject all
   - **Answer:** Apply all
   - **Rationale:** several fixes as first written would not meet their own success criteria.
2. **[Architecture]** #10/#16: Core is published on 0.0.0.0:8000, so the tunnel and Wi-Fi clients reach it from the same Docker gateway and no CIDR can tell them apart. Which model?
   - Options: Bind 127.0.0.1:8000 (Recommended) | Keep LAN, trust headers only with a shared secret | Trust no header
   - **Answer:** Bind 127.0.0.1:8000
   - **Rationale:** the only option that lets Core trust `CF-Connecting-IP` without letting LAN clients forge it. The frontend port is bound the same way for the same reason.
3. **[Tradeoffs]** D4 unfriend: demoting both members can be undone with `/accept`, hides the history and is not restored on re-friend. Which way?
   - Options: Gate DMs on friendship (Recommended) | Demote both and gate `/accept`
   - **Answer:** Gate DMs on friendship
   - **Rationale:** history stays readable, and re-friending needs no extra step.
4. **[Scope]** #4: the review asked for "drop old fixes OR label the time"; the plan did both plus `location_at` on the server, the email and OpenAPI (C5). Which scope?
   - Options: App only (Recommended) | Keep C5
   - **Answer:** App only
   - **Rationale:** removes cross-phase coupling before the freeze; the email shows no fix time.
5. **[Assumptions]** D1: after how long is an SOS stuck in DISPATCHING closed (no SMS resend, its pending email deleted)?
   - Options: 10 min (Recommended) | 2 min | 30 min
   - **Answer:** 10 min
6. **[Risks]** D3: how long a grace window for a replayed refresh token (once, same user agent, successor not revoked)?
   - Options: 30 s (Recommended) | 10 s | No window
   - **Answer:** 30 s
7. **[Scope]** #5: the app only knows `queued` or `unavailable` and never asks again. How far should the fix go?
   - Options: Server side only (Recommended) | Add SENT/FAILED in the app
   - **Answer:** Server side only

#### Confirmed Decisions
- D1 10 min, D2 30 min (unchanged), D3 30 s with sibling issue, D4 friendship gate, D5 loopback ports, D6 #5 server only.

#### Impact on Phases
- Phase 1: #4 app only; #13 snapshot, persisted flag and owner; #21 part count only; flush moved and bounded; stale email row deleted.
- Phase 2: `clearIfCurrent`; exact-alarm banner dropped.
- Phase 3: loopback ports and peer-IP check; reset applies the password after MFA; `verify-otp` keeps its response union; grace issues a sibling.
- Phase 4: C5 dropped; SOS replay result untouched and pre-DATA retry only; unavailable path keeps no-claim with its own keys; attachments authorised from the key; SSE slot taken last; presence broadcast centralised; D4 friendship gate.
- Phase 5: visitor IP on every Core call; reset finishes TOTP in the form; exact attachment path regex; `conversation_id` on upload.
- Phase 6: URL resolved with `HttpUrl.resolve`; cache cleared through `UserDataCleanup`.
- Phase 7: OpenAPI list and tunnel docs updated.

### Whole-Plan Consistency Sweep
- Files reread: plan.md, phase-01 to phase-07
- Decision deltas checked: 9 (C2 reset order, C4 loopback ports, C5 dropped, C6 key-based auth and required upload conversation, D1 email delete, D3 sibling issue, D4 friendship gate, D6 server-only #5, #11 banner dropped)
- Reconciled stale references: 7 (Phase 1 `SosApi.kt` ownership and `location_at` step, Phase 4 `schemas/emergency.py` ownership and section 3, Phase 6 `SessionCleaner` edit, Phase 2 `MedsScreen`/`MedsViewModel` ownership, Phase 7 OpenAPI list)
- File ownership across Phases 1-6: no file is edited by two phases
- Unresolved contradictions: 0
