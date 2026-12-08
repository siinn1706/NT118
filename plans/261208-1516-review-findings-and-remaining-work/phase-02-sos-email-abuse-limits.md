---
phase: 2
title: "SOS email abuse limits"
status: completed
priority: P1
effort: "3h"
dependencies: []
---

# Phase 2: SOS email abuse limits

> Status note: the server part is complete. The app part landed after it: `SosApi` accepts the optional `delivery` field (`queued` | `unavailable`), the countdown screen shows the unavailable case, and an SOS email dropped from the outbox after 24 h is marked undelivered. Still open: a live SOS on the device, with SMTP configured and without it.

## Goal
Stop `POST /v1/emergency/sos` from being usable as an email relay, and make its rate limit atomic and its response honest.

## Context
- Contacts are format-checked only; an attacker can point 5 contacts at victims and send ~90 emails/hour/account.
- `take_rate_slot` (`app/services/emergency_sos.py:101-114`) uses separate `SET NX EX`, `INCR`, `DECR`; if the key expires between them it is recreated without TTL and the user gets 429 forever.
- The response says `emailed=N` before the background task sends anything.

## Files to Create / Modify
- Modify: `server/backend/app/services/emergency_sos.py`, `server/backend/app/api/v1/endpoints/emergency_sos.py`, `server/backend/app/schemas/emergency.py`
- Reuse: `server/backend/app/core/rate_limit.py` (atomic Lua script)
- Modify: `server/backend/app/core/config.py` (new limits with defaults)
- Tests: `server/backend/tests/api/v1/test_emergency_sos_endpoint.py`, new `server/backend/tests/services/test_emergency_sos_limits.py`
- Contract: `server/contracts/openapi/core-api.yaml`

## Tasks & Steps
1. Replace `take_rate_slot`/`release_rate_slot` with the atomic sliding-window helper from `core/rate_limit.py`; test that the key always carries a TTL.
2. Add a per-user daily cap (default 10 SOS alerts/24 h) and a global hourly cap (default 50 alerts) with settings in `config.py`; return 429 with `Retry-After`. Caps count alerts, not emails, and a user's first alert in a 24 h window is never rejected by the global cap.
3. Subject: keep user free text out of the subject (`[SOS] Liên hệ khẩn cấp HealthOS cần hỗ trợ`); the name stays escaped in the body only.
4. Response honesty: when SMTP is not configured, do not claim the event; return `emailed=0` and a `delivery: "unavailable"` field. Otherwise return `delivery: "queued"`. Update the schema, OpenAPI and the app's `SosApi` DTO (optional field, ignored-unknown safe).

## Commits
One per step (4) plus one `docs(contract)` commit for OpenAPI.

## Verification
- `pytest tests/api/v1/test_emergency_sos_endpoint.py tests/services/test_emergency_sos_limits.py`

## Out of scope
Contact double opt-in (see plan.md).
