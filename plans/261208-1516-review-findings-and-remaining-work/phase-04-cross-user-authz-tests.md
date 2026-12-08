---
phase: 4
title: "Cross-user authorization tests"
status: completed
priority: P1
effort: "3h"
dependencies: [2, 3]
---

# Phase 4: Cross-user authorization tests

> Status note: the suite runs and passes, but only the 51 owner-scoped matrix rows whose module has a seeder are exercised. The other 58 (admin, conversations/chat REST, OAuth links, exports, visit briefs) are marked `Audited: no` and listed in the test with a reason; a guard test fails if a new row has neither a seeder nor a reason. Adding seeders for those modules is follow-up work.

## Goal
Make `tests/api/v1/test_authz_cross_user.py` run on every test pass instead of skipping, and cover the friends and SOS routes.

## Context
`tests/_helpers/matrix_loader.py` reads `plans/260522-1931-backend-authz-idor-audit/idor-audit-matrix.md`, which exists neither in this repo nor in NT208_HealthOS, so the module is always skipped, including `test_security_logs_hides_access_denied_events`, which needs no matrix.

## Files to Create / Modify
- Create: `server/backend/tests/fixtures/idor-audit-matrix.md` in the format `matrix_loader.py` parses, generated from the FastAPI route table for every route with a path id owned by a user.
- Modify: `server/backend/tests/_helpers/matrix_loader.py` (new path)
- Modify: `server/backend/tests/api/v1/test_authz_cross_user.py` (no module-level skip; a missing matrix fails)
- Optional create: `server/backend/scripts/dump_idor_routes.py` to regenerate the matrix rows.

## Tasks & Steps
1. Read the loader's row format; write a script that lists `{id}` routes from `app.main.app.routes`.
2. Generate the matrix, review each row's expected status (403/404) by reading the endpoint, commit it.
3. Remove the skip; add rows for friends (`/friends/requests/{id}/*`, `/friends/{id}`) and SOS.
4. Run the suite; any real IDOR it finds is fixed in its own `fix(...)` commit.

## Commits
Loader/fixture, test un-skip, new rows, and one per real fix found.

## Verification
- `pytest tests/api/v1/test_authz_cross_user.py -v` shows tests collected and passing, zero skipped.
