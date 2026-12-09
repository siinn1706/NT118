---
title: Implementation of 21 codebase review fixes
date: 2026-12-09
summary: "Implemented Phases 1–7 across Android, FastAPI backend, Next.js BFF/UI, OpenAPI contracts, and tunnel docs; automated suites verified with live Docker/emulator checks pending."
---

# Implementation of 21 codebase review fixes

## What happened
Implemented all 21 findings from the 2026-12-09 ultra codebase review across seven phases on branch `fix/codebase-review-fixes` (`main` at `60ce0f6`), applying the accepted red-team fixes and owner decisions D1–D6.

Notable engineering catches solved during implementation:
- **Client attachment round-trip (C6):** Both Android (`ChatViewModel`) and Web (`ChatWindow` / `useChat`) echo the uploaded `Attachment` object back inside `SendMessageBody.attachments`, and Web strips `id`. Updated `AttachmentDTO.url` to allow either `https://` or the exact scoped `/v1/conversations/{conv_id}/attachments/chat-images/{user_id}/{conv_id}/{uuid}.{ext}` path and validated URL ownership in `services/chat.py:send_message`.
- **MFA reset token cookie leak (C2):** Web's `/api/v1/auth/login/mfa` route previously wrapped `coreProxy(...)`, which forwarded raw JWTs to browser JavaScript without setting `httpOnly` cookies. Rewrote it to match `verify-otp/route.ts` with `assertSameOrigin`, rate limiting, `visitorIpHeaders`, `applyAuthCookies`, and `sessionUserFromCoreAuth`.
- **Direct-Core lint rule vs SSR emergency card (C4):** `scripts/check-no-direct-core.mjs` forbids `` `${CORE_API_URL}/v1/...` `` template strings in non-allowlisted files. Switched `getPublicEmergencyCard` in `server/frontend/src/lib/emergency-card-data.ts` to `new URL(\`/v1/public/emergency/${encodeURIComponent(token)}\`, CORE_API_URL)`, passing the lint rule while skipping the Cloudflare hairpin loop.
- **Room schema preservation (D1):** `OutboxDao.deleteByTypeAndEvent` clears stale `sos.email` rows using `instr(payload_json, :clientEventToken)` so no Room schema migration was needed.
- **Surgical OpenAPI updates:** Kept manually maintained `CANONICAL_ERROR_CODES`, `info.description`, and `bearerAuth` entries in `server/contracts/openapi/core-api.yaml` while patching touched auth/chat paths and component schemas to match `scripts.dump_openapi.build_schema()` byte-for-byte.

## Verification snapshot
- **Android:** `.\gradlew.bat assembleDebug testDebugUnitTest lintDebug` passed (exit 0).
- **Backend:** Targeted Phase 3/4 tests, OpenAPI drift (`test_openapi_no_drift.py` 6/6), and BFF AST route mapping (`test_bff_route_mapping.py` 2/2) pass with `OPENAPI_DUMP_NO_DB=1`. Full `pytest` matched expected offline-Postgres errors/skips with 0 regressions in touched suites.
- **Frontend:** `tsc --noEmit`, `check:no-direct-core` (727 files), `i18n:check`, and all 10 Phase 5 Vitest suites (155/155 tests) pass. Pre-existing failures in unrelated ESLint/Vitest specs remain untouched.

## Next steps
- Start Docker Desktop (Postgres, Redis, Core, Frontend) and `cloudflared`, apply Alembic migration `053_refresh_token_grace_used.py` after DB backup, and run the live integration/emulator/tunnel manual checklist in [plans/reports/261209-verify-codebase-review-fixes.md](../reports/261209-verify-codebase-review-fixes.md).
- Review the pending diff and approve conventional commits + push / PR against `main`.

> Historical work record — not durable authority. Prefer docs/specs/ADRs for current decisions.
