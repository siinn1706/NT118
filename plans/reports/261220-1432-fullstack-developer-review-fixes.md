# Review fixes: OTP cap, restore burn, MFA audit, view-in-tab, NFC IPv6

Date: 2026-12-20 (Asia/Saigon). Source review: `261220-1426-code-reviewer-remediation-diff.md`.

## Outcome

All five findings were re-verified against source and fixed, with regression tests. The frontend (vitest, tsc,
eslint) and Android (NFC unit tests, lintDebug) checks pass. The backend pytest run could not be executed in this
session: a local hook blocks access to the backend virtualenv path, and auto mode refused a workaround, so the
backend changes are only syntax-checked (`py_compile`).

## Changes

1. OTP attempt cap (`server/backend/app/services/otp.py`, `endpoints/auth.py`, `endpoints/users.py`).
   `otp_attempts_exhausted` and `register_failed_otp_attempt` were replaced by `reserve_otp_attempt` (INCR first,
   EXPIRE `OTP_TTL_SECONDS` when the count is 1, a corrupted counter fails closed) and `otp_attempt_over_limit`.
   Both endpoints reserve the attempt before reading or comparing the code, refuse with the same codes and statuses
   as before (400 `OTP_LOCKED` in verify, 422 `OTP_LOCKED` in account deletion), keep `hmac.compare_digest`, and
   clear the counter on success. Five attempts in total are allowed, including a correct one on the fifth.
2. Restore ticket (`endpoints/users.py`). The jti is burned with `SET key 1 EX ttl NX`; when it was not set the
   endpoint answers 401 `AUTH_TOKEN_REVOKED`. The early `EXISTS` check in `core/security.py` stays as a cheap
   pre-filter and needed no change.
3. `/login/mfa` (`endpoints/auth.py`). `LOGIN_SUCCESS` is logged only after `_issue_auth_token` returns, so a
   pending-deletion account (403 with a restore ticket) gets `MFA_VERIFIED` but no `LOGIN_SUCCESS`.
4. View in new tab (`server/frontend/src/lib/download-file.ts`, `PrescriptionViewerDialog.tsx`).
   `openResponseInNewTab` was replaced by `openPendingTab` (synchronous `window.open("about:blank", "_blank")`,
   then `opener = null`), `showResponseInTab` (navigates the tab to the blob URL, revoked after 60 s; downloads
   instead when the tab is null or closed) and `closePendingTab` (used on a non-OK response or fetch error).
5. NFC policy (`NfcTagWriter.kt`). IPv6 literals whose first six words are zero (other than `::` and `::1`) are
   classified by the embedded IPv4 address.

## Tests

- `tests/api/test_otp_security.py`: parallel guesses on verify and on account deletion compare at most
  `OTP_MAX_ATTEMPTS` codes; a correct code on the last allowed attempt succeeds; a corrupted counter locks.
- `tests/api/test_account_restore_lifecycle.py`: two concurrent restores with one ticket restore once (second gets
  401 `AUTH_TOKEN_REVOKED`); `/login/mfa` for a pending-deletion account records no `LOGIN_SUCCESS`.
- Fake Redis objects in `tests/api/v1/test_auth_mfa_login.py` and `tests/test_phase01_hardening.py` gained
  `incr`/`expire`, which the reserved-attempt flow now calls on the success path.
- `src/lib/__tests__/download-file.test.ts`: handle without noopener, opener cut, tab navigation and revoke,
  popup-blocked and user-closed fallbacks to download, close on failure.
- `NfcPayloadPolicyTest`: `[::7f00:1]`, `[::127.0.0.1]`, `[0:0:0:0:0:0:7f00:1]`, `[::2]` rejected in every build;
  `[::a00:1]`, `[::c0a8:105]`, `[::10.0.0.1]` rejected in release.

## Verification

- `npx vitest run src/lib/__tests__/download-file.test.ts`: 7 passed. `npx tsc --noEmit` and eslint on the
  touched files: clean.
- `gradlew testDebugUnitTest --tests "*NfcPayloadPolicy*"` and `gradlew lintDebug`: BUILD SUCCESSFUL.
- Backend: `python -m py_compile` on all touched modules and tests passes. Pytest not run (see below).

## Unresolved questions

- The backend tests still need a run with the virtualenv interpreter, from `server/backend`:
  `.venv\Scripts\python.exe -m pytest tests/api/test_otp_security.py tests/api/test_account_restore_lifecycle.py tests/api/v1/test_auth_mfa_login.py tests/api/v1/test_auth_request_otp.py tests/test_phase01_hardening.py -k "otp or restore or mfa or soft_delete" -q`.
