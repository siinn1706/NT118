# Code review: post-ultra-review remediation diff (working tree vs HEAD)

Date: 2026-12-20 (Asia/Saigon). Branch: `feat/healthos-hardening-and-mobile-upgrades`. Read-only review; no source files were edited.

## Outcome

I found no critical or high-severity defects in the remediation diff. The account-restore ticket flow gates correctly on
every sign-in path I traced. Soft-deleted accounts never receive an access or refresh token. MFA accounts get a
`restore_ticket` only after `/login/mfa`. The `typ` claim is enforced, and `purge_at` and the `tokens_invalidated_at`
cutoff are checked. Refresh rotation refuses deleted accounts on both branches. WS auth now fails closed, image fetches
in ai-worker are pinned to the validated IPs, and WeasyPrint uses a deny-all fetcher. The `/file` streams check
ownership, clamp the MIME type and set `nosniff`.

I found five concrete issues, rated medium and low. The most important is that the new Redis OTP attempt counter is
read before the code is compared, so parallel requests can make more guesses than the limit allows.

Scope: server auth/security/OTP/restore, ws, ai-worker image loader, report PDF, `/file` endpoints and BFF routes,
health_sync, chat, env/compose, and the Android safety/SMS/SOS/NFC/PPG/OCR/home/share/haptics/nav changes. Skipped as
instructed: `server/backend/app/main.py`, `server/backend/tests/ws/*`, `tests/contracts/test_mobile_route_mapping.py`,
`docs/`, and the launcher icon, themes.xml and small-icon lines.

## Findings (most severe first)

### 1. Medium: the OTP attempt cap can be exceeded by parallel guesses
- `server/backend/app/api/v1/endpoints/auth.py:1268-1289` (`verify_email_otp`) and
  `server/backend/app/api/v1/endpoints/users.py:525-537` (`soft_delete_account`).
- The gate `otp_attempts_exhausted()` reads the counter, then the code is compared, and only a wrong guess calls
  `register_failed_otp_attempt()` (INCR). N concurrent requests all pass the read while the count is below 5, then all
  compare against the `stored_hash` they already read. The `redis.delete(key)` that runs when failures reach the max
  does not stop requests that are already past the read. The per-IP `rate_limit_otp_verify` limits a single IP, but an
  attacker with several IPs can make many more than `OTP_MAX_ATTEMPTS` guesses per OTP window. The INCR is atomic, but
  the gate around it is not, which misses the plan's "atomic counter" intent.
- Fix: reserve the attempt before comparing. Run `count = INCR` (with `EXPIRE` when `count == 1`), refuse when
  `count > OTP_MAX_ATTEMPTS`, and call `clear_otp_attempts` on success. Do the same in `soft_delete_account`.

### 2. Low: restore-ticket burn is check-then-set, not atomic
- `server/backend/app/core/security.py:300-306` runs `EXISTS` on the blacklist, and later
  `server/backend/app/api/v1/endpoints/users.py:648-657` runs `SETEX`.
- Two concurrent `POST /users/me/restore` requests with the same ticket can both pass `EXISTS` and both restore. The
  restore is idempotent, and `tokens_invalidated_at` moves forward, so the only effect is a duplicate
  `ACCOUNT_DELETION_CANCELLED` audit row. The ticket is still not strictly single-use.
- Fix: in the endpoint, use `SET key 1 EX ttl NX` and return 401 `AUTH_TOKEN_REVOKED` when it was not set.

### 3. Low: `/login/mfa` records `LOGIN_SUCCESS` for a soft-deleted account that is refused a session
- `server/backend/app/api/v1/endpoints/auth.py:560-590`. `reset_failed_login_attempts`, `MFA_VERIFIED` and
  `LOGIN_SUCCESS` are written before `_issue_auth_token(..., mfa_passed=True)`. `_raise_pending_deletion` then commits
  them (auth.py:226) and answers 403 `ACCOUNT_PENDING_DELETION`. The security audit trail shows a successful login that
  issued no session. Committing `MFA_VERIFIED` and the pending password hash is intended. `LOGIN_SUCCESS` is not.
- Fix: log `LOGIN_SUCCESS` only after `_issue_auth_token` returns, or skip it when `user.deleted_at` is set.

### 4. Low: "View" on a prescription attachment can fail silently
- `server/frontend/src/lib/download-file.ts:44-50`, called from
  `server/frontend/src/components/dashboard/appointments/PrescriptionViewerDialog.tsx:312`.
- `window.open` now runs only after `await fetch(...)` and `await res.blob()`. For a slow or large asset the click's
  transient user activation can expire first, so the popup blocker drops the tab. Also, `window.open` with `"noopener"`
  always returns `null`, so the `boolean` return value cannot detect this, and the caller ignores it. The user sees
  nothing and gets no toast.
- Fix: open a blank tab synchronously in the click handler and set its `location` to the blob URL. Alternatively, fall
  back to `saveResponseAsFile`, or show a toast when the blob takes longer than a short threshold.

### 5. Low: an IPv4-compatible IPv6 literal passes the NFC public-host policy
- `app/src/main/java/vn/uit/healthos/feature/safety/card/NfcTagWriter.kt:183-201` (`classifyIpv6`).
- Only `::`, `::1` and `::ffff:a.b.c.d` are mapped. A deprecated IPv4-compatible form such as `[::7f00:1]`
  (`::127.0.0.1`) or `[::a00:1]` falls through to `PUBLIC_IP`, so release builds accept `https://[::7f00:1]/e/x`. The URL
  comes from the user's own backend `share_url`, so exploitation is unlikely. Still, the policy's stated invariant
  (reject loopback, private and unspecified addresses) does not hold for this form.
- Fix: when the first six words are zero, classify by the embedded IPv4 in bytes 12 to 15, as the `::ffff:` branch
  already does.

## Checked and found correct (no action)
- Restore flow: `_issue_auth_token` refuses `deleted_at` on every path (password, OTP login and signup, OAuth exchange,
  mobile handoff, reset-password, `/login/mfa`). The ticket is minted only when `mfa_passed` is true or MFA is off.
  `get_current_user_for_restore` requires `typ` in {`restore_ticket`, `access`} and a `jti`, checks the blacklist and
  the `iat` cutoff. Soft delete sets `tokens_invalidated_at`, so pre-deletion access tokens cannot restore.
  `decode_token_with_type(expected_type="access")` rejects the ticket on every other endpoint. Refresh rotation refuses
  deleted accounts and pre-cutoff sessions on both branches.
- `hmac.compare_digest` is used for the OTP hash and the smoke secret. The smoke ticket subject must be a configured,
  non-AI-bot UUID. `auth_first_frame` requires a `jti` and closes with 1013 when Redis is unavailable.
- ai-worker `_PinnedNetworkBackend` refuses any host other than the validated one. IPv4-mapped addresses are normalised.
  Relative redirects go through `urljoin` and are re-validated each hop. `trust_env=False` is set.
- The WeasyPrint `url_fetcher` raises for every URL. `clinical_header` loads emergency and medication PHI only when
  `include_sensitive` is true, and medications additionally require the `medication` section. Android sending
  `includeSensitive = true` matches the accepted plan decision ([RT#1]/[RT#2]).
- All four `/file` endpoints authorise through owner-scoped service lookups (`_get_owned_appointment` and
  `export_svc.get_request(user.id, ...)`). They validate the storage key, serve only allow-listed MIME types inline
  (others become `application/octet-stream` attachments) and always set `nosniff`. The BFF routes return the bytes, never
  a MinIO URL, and force `nosniff`.
- `health_sync` uses a savepoint per chunk and for deletions. Tokens stay frozen per failed record type, and all tokens
  stay frozen when deletions fail or a metric type is unmapped. The mapping matches `_HC_RECORD_TYPES`.
- `SmsSender` stays API-safe at minSdk 29: `activeModemCount` is gated at R, `SmsManager` via `getSystemService` and
  `createForSubscriptionId` at S, and static `getSubscriptionId` at U (each wrapped in `runCatching`). The failover is
  tagged by attempt, limited to one retry, and `beginSmsFailover` prevents double retries.
- The locked SOS banner shows only static strings. `sosBannerMode` returns Interactive only when the gate is
  `LockGate.Open`. `NfcWriteTagDialog` keeps `writingGuard` latched after a successful write and releases it on every
  other exit, and dismissal is blocked while writing.

## Verification limits
- No tests were run. The ai-worker test import fails on this host (`httpx` is not installed in the global Python), and
  the backend tests need Postgres and Redis. The Android unit tests and Gradle build were not run.

## Unresolved questions
- Should OAuth-only accounts with MFA enabled be able to restore? Today `/auth/token` and the mobile handoff return
  `restore_requires_mfa` with no challenge to complete. Such a user can still restore through OTP login followed by
  `/login/mfa`, but the client UI for that route is out of this phase's scope.

Status: DONE
Summary: I found no critical or high issues in the remediation diff. I found one medium issue (the OTP attempt cap can
be raced) and four low issues (non-atomic restore-ticket burn, a misleading `LOGIN_SUCCESS` audit row for refused
deleted accounts, a silent popup-blocked "View" in the web app, and an IPv4-compatible IPv6 gap in the NFC policy).
