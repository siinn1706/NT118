---
phase: 5
title: "Web frontend"
status: in-progress
priority: P2
effort: "5h"
dependencies: [3, 4]
---

# Phase 5: Web frontend

## Goal
Every BFF call to Core carries the visitor's IP so each person has their own rate-limit bucket, the web reset-password form follows the ticket contract and completes TOTP itself, and web chat still shows images after the attachment URL change.

Findings: #7 (web side), web side of #2 and #6, and the web consequence of #8 from [the review report](../reports/261209-0830-code-review-codebase-ultra.md).

Contracts C1, C2, C4 and C6 are fixed in [plan.md](./plan.md), so this phase can be written in parallel and checked against Phases 3 and 4 at the end.

## File ownership
Paths under `server/frontend/src/`.
- Create: `lib/client-ip.ts` (one helper that resolves the visitor IP)
- Modify: `lib/core-api-proxy.ts` (send the visitor IP), `lib/emergency-card-data.ts`, `app/[locale]/e/[token]/page.tsx` (only to pass the visitor IP), `app/api/v1/public/emergency/[token]/route.ts`
- Modify (visitor IP header only, unless listed again below): `app/api/v1/auth/route.ts`, `app/api/v1/auth/login/route.ts`, `app/api/v1/auth/login/mfa/route.ts`, `app/api/v1/auth/request-otp/route.ts`
- Modify: `components/shared/auth/ForgotPasswordForm.tsx`, `app/api/v1/auth/reset-password/route.ts`, `app/api/v1/auth/verify-otp/route.ts` (pass `reset_token` through, visitor IP)
- Modify: `lib/attachment-trust.ts`, `components/dashboard/chat/ChatWindow.tsx` (send `conversation_id` on upload); create `app/api/v1/conversations/[id]/attachments/[...key]/route.ts`
- Tests: the matching files under `__tests__/` and `lib/__tests__/`

## Tasks & Steps

### 1. Forward the visitor's IP on every Core call (#7, #10 web side; contract C4)
<!-- Red Team: only the card BFF forwarded an IP, it copied client headers, and the card page looped through Cloudflare -->
1. `lib/client-ip.ts` exports `visitorIp(headers)`: `cf-connecting-ip` when present (ports are bound to loopback in Phase 3, so only cloudflared can set it), else the right-most `x-forwarded-for` entry, else `x-real-ip`. Never the first XFF entry.
2. `core-api-proxy.ts` and the hand-rolled auth routes listed above set `X-Forwarded-For: <visitorIp>` and `CF-Connecting-IP: <visitorIp>` on the Core request and do not copy inbound forwarding headers.
3. The public card: `app/[locale]/e/[token]/page.tsx` reads `visitorIp(headers())` and passes it to `getPublicEmergencyCard(token, clientIp)`, which calls Core through `CORE_API_URL` (server side), not `NEXT_PUBLIC_APP_URL`, so the request never leaves through Cloudflare. The BFF route uses the same helper.
4. Tests: `visitorIp` prefers `cf-connecting-ip` and uses the right-most XFF entry; the proxy sets both headers and drops inbound copies; the card fetch goes to the Core origin with the visitor IP.

### 2. Reset password ticket and MFA (web side of #2, #6; contracts C1, C2)
<!-- Red Team: /login cannot finish TOTP; the reset BFF returned raw tokens -->
1. `ForgotPasswordForm` keeps `reset_token` from the verify-otp response in component state and sends it in the reset-password body.
2. `reset-password/route.ts` never returns tokens in the body: on tokens it sets the auth cookies the way `verify-otp/route.ts` does and returns `{ data: { reset: true } }`; on `mfa_required` it returns the challenge fields only.
3. On `mfa_required`, `ForgotPasswordForm` shows a TOTP step and posts to the existing `/api/v1/auth/login/mfa` BFF route, which completes the reset (Phase 3 applies the new password there) and sets cookies. No change to `LoginForm`.
4. Map 400 `RESET_TOKEN_INVALID` to the existing "OTP expired, start again" message.
5. Tests: the reset body includes the ticket; the BFF response body never contains `refresh_token`; the MFA branch posts to `/api/v1/auth/login/mfa`.

### 3. Web chat images through the API (web consequence of #8, contract C6)
<!-- Red Team: exact path match; uploads need conversation_id -->
1. Add the BFF route `GET /api/v1/conversations/[id]/attachments/[...key]` that forwards to Core with the session's bearer token (follow the existing `conversations/[id]/messages` route for auth) and streams the body and content type back.
2. In `sanitizeAttachmentForRender`, accept a relative path only when it matches exactly `^/v1/conversations/<uuid>/attachments/chat-images/<uuid>(/<uuid>)?/<uuid>\.(jpg|jpeg|png|webp)$` (no `..`, no percent-encoding), and rewrite it to `/api/...`; keep the HTTPS and allowlist rules for absolute URLs.
3. `ChatWindow.tsx` sends `conversation_id` with every image upload (Phase 4 makes it required).
4. Tests: a Core attachment path is rewritten and accepted; `javascript:`, `..` and other relative paths are rejected; the upload form carries `conversation_id`.

## Verification
- From `server/frontend`, through `ak host gate --`: `npm run lint`, `npx tsc --noEmit`, and `npx vitest run emergency attachment-trust ForgotPassword` pass.
- Manual: open `/e/<token>` from two browsers behind the tunnel; the Core access log shows two different truncated IPs.

## Success criteria
- [x] Scans and web sign-ins from different visitors land in different rate-limit buckets, and a client cannot choose its bucket with a header.
- [x] The web reset form completes with the ticket, finishes TOTP for MFA-on users, and no token reaches page JavaScript.
- [x] Web chat renders an image whose URL is the Core attachment path.

## Risk assessment
- If the tunnel does not set `CF-Connecting-IP`, the helper falls back to the right-most `X-Forwarded-For` entry, which cloudflared appends.
- `LoginForm` still cannot finish TOTP for a normal password login; that gap predates this plan and is listed in Out of scope.
- The script names in `package.json` may differ; use the existing lint/test scripts rather than adding new ones.
