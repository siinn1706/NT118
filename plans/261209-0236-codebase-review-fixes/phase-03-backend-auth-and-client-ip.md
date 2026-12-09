---
phase: 3
title: "Backend auth and client IP"
status: in-progress
priority: P1
effort: "6h"
dependencies: []
---

# Phase 3: Backend auth and client IP

## Goal
A password reset can only be completed by whoever verified the OTP, OTP sign-ins honour TOTP, a lost refresh response no longer signs the user out, and rate limits key on the real client IP behind the tunnel.

Findings: #2, #6, #10, #14, #16 and the Core side of #7 from [the review report](../reports/261209-0830-code-review-codebase-ultra.md).

## File ownership
Paths under `server/backend/`.
- Modify: `app/api/v1/endpoints/auth.py`, `app/schemas/auth.py`, `app/services/refresh_tokens.py`, `app/core/rate_limit.py`, `app/core/config.py`, `app/api/v1/endpoints/emergency_public.py`
- Modify: `server/infra/env/backend.env.example`: document `TRUSTED_PROXY_CIDRS`
- Modify: `server/infra/docker/docker-compose.dev.yml`: bind the published Core and frontend ports to `127.0.0.1` (ports lines only)
- `/v1/auth/login/mfa` lives in `auth.py` (line 330), already owned here
- Tests: extend `tests/api/v1/test_auth_reset_password.py`, `tests/api/v1/test_auth_mfa_login.py`, `tests/api/v1/test_auth_refresh.py`; create `tests/services/test_client_ip.py` and `tests/api/v1/test_emergency_public_client_ip.py` (no public-card endpoint test file exists today)

## Tasks & Steps

### 1. Reset ticket (#2, contract C1)
1. In `verify-otp` with `purpose="reset_password"`: generate `secrets.token_urlsafe(32)`, store `auth:otp:reset_ticket:{sha256(ticket)}` → lower-cased email with `OTP_TTL_SECONDS`, and return it as `OtpVerified.reset_token`. Stop writing `auth:otp:reset_verified:{email}`.
2. `ResetPasswordBody` gains required `reset_token: str` (16-128 chars). `/reset-password` GETDELs the ticket key, compares the stored email with `body.email` (case-insensitive), and returns 400 `RESET_TOKEN_INVALID` when missing or mismatched. Keep the HIBP check before consuming the ticket.
3. Add `rate_limit_password_reset = ip_rate_limiter(max_requests=5, window_seconds=60, route_key="password_reset")` and depend on it in `/reset-password`.
4. Tests: a call without the ticket, with another email's ticket, or a reused ticket fails; the happy path still returns tokens.

### 2. MFA after OTP login and reset (#6, contract C2)
<!-- Red Team: verify-otp response model; reset changed the password before MFA -->
1. Extract the password-login MFA branch (`auth.py:295-310`) into `_mfa_challenge_or_token(db, redis, user, request)`, returning `MfaLoginRequired` when `user.mfa_enabled`, else the issued token.
2. `verify-otp` (`purpose="login"`) uses it. Its `responses={200: ...}` documents the union it can return (`OtpVerified`, `AuthToken`, `MfaLoginRequired`); do not set `response_model=AuthLoginResponse` there, because the reset and delete-account purposes return `OtpVerifiedResponse`.
3. `/reset-password` for an MFA-off user changes the password, revokes refresh tokens and issues tokens as today. For an MFA-on user it changes nothing yet: it stores the new password hash in Redis next to the MFA challenge (same TTL as the challenge) and returns `MfaLoginRequired`. `/v1/auth/login/mfa`, on a valid TOTP for a challenge that carries a pending hash, applies the hash, revokes the user's refresh tokens, then issues tokens. `/reset-password` switches to `AuthLoginResponse`.
4. Tests: an MFA-on user gets `mfa_required` from both paths and finishes with `/auth/login/mfa`; after a reset challenge without TOTP the old password still works and no session is revoked; an MFA-off user still gets tokens; a contract test checks that `reset_token` appears in the `verify-otp` spec.

### 3. Refresh grace window (#14, decision D3)
<!-- Red Team: replay revoked the legitimate successor; no clock helper -->
1. In `rotate_refresh_token`, when the presented session is revoked with `replaced_by_id` set, `revoked_at` is within `REFRESH_REUSE_GRACE_S` (30 s), the successor is still active, the presented session has not used its grace yet, and the request's normalised `user_agent` equals the stored one: issue a sibling token in the same family without revoking the successor, mark the presented session `grace_used` (persisted), and log `reuse_within_grace`.
2. Any other replay (outside the window, second replay, different user agent, or successor revoked) keeps today's family revocation.
3. Tests freeze time by monkeypatching `refresh_tokens._utc_now` (no clock helper exists today): replay within 30 s returns a fresh pair and the successor stays valid; a second replay revokes the family; a replay after 31 s revokes the family; a replay with another user agent revokes the family.
4. If `grace_used` needs a column, add an Alembic migration in this phase; back up the dev database first.

### 4. Real client IP (#10, #16, Core side of #7; contract C4)
<!-- Red Team + Validation: LAN clients could spoof the header; owner chose loopback-only ports -->
1. `docker-compose.dev.yml`: publish Core as `127.0.0.1:8000:8000` and the frontend as `127.0.0.1:3000:3000`. Only host processes (cloudflared, the Android emulator through `10.0.2.2`) and the compose network reach them; the Wi-Fi fallback on port 8000 is dropped (Phase 7 updates `docs/backend-tunnel.md`).
2. Add `trusted_proxy_cidrs: str = "127.0.0.1/32,::1/128,172.16.0.0/12,192.168.65.0/24"` to `Settings` (env `TRUSTED_PROXY_CIDRS`); the last range covers Docker Desktop's host gateway on Windows.
3. Add `client_ip(request) -> str | None` in `app/core/rate_limit.py`: if the socket peer is in a trusted CIDR, use `CF-Connecting-IP`, else the right-most `X-Forwarded-For` entry that is not itself trusted; otherwise use the socket peer. Never trust headers from an untrusted peer.
4. `ip_rate_limiter` keys on `client_ip(request)`. `emergency_public.py` uses `client_ip(request)` instead of the first XFF entry, keeping the existing 400 when no IP is found.
5. Tests for `client_ip`: untrusted peer with a spoofed XFF gives the peer IP; trusted peer with `CF-Connecting-IP` gives that IP; trusted peer with a chain gives the right-most untrusted entry.
6. Live check: log the socket peer once per request at debug level, call Core through the tunnel and from the emulator, and confirm the peer is inside `TRUSTED_PROXY_CIDRS`; adjust the default if it is not.

## Verification
- From `server/backend`: `pytest tests/api/v1/test_auth_reset_password.py tests/api/v1/test_auth_mfa_login.py tests/api/v1/test_auth_refresh.py tests/services/test_client_ip.py tests/api/v1/test_emergency_public_client_ip.py` pass (run through `ak host gate --`).
- `pytest tests/api/v1/test_authz_cross_user.py` still passes.
- `tests/contracts` will fail until Phase 7 updates `server/contracts/openapi/core-api.yaml`; that is expected here.
- The known pre-existing failure set (32 failed, 8 errors) does not grow.

## Success criteria
- [x] `/reset-password` without the ticket from this user's `verify-otp` fails, and it is rate limited.
- [x] OTP login and reset return an MFA challenge for MFA-on users.
- [x] A refresh replayed within 30 s does not sign the user out.
- [x] Behind a trusted proxy, two clients with different `CF-Connecting-IP` get separate rate-limit buckets; a spoofed XFF from an untrusted peer is ignored.
- [ ] Ports 8000 and 3000 are not reachable from the LAN; the tunnel and the emulator still work.
- [x] An MFA-on reset changes the password only after TOTP succeeds.

## Risk assessment
- `172.16.0.0/12` and the Docker Desktop range trust every bridge peer. That is safe only because the published ports are bound to loopback; re-exposing them on a LAN reopens header spoofing.
- Physical phones on the same Wi-Fi can no longer use `http://<laptop-LAN-IP>:8000`; they must use the tunnel.
- The contract change breaks the web reset form until Phase 5 lands; ship Phases 3 and 5 together.
- The grace window lets a stolen previous token be used once within 30 s from the same user agent, without signing out the real user; that is the trade-off recorded as decision D3.
