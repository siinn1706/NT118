# Red-team adjudication: codebase-review-fixes plan

Four reviewers looked at the plan (Security Adversary, Failure Mode Analyst, Assumption Destroyer, Scope & Contracts). Between them they raised 38 findings. After removing duplicates, 15 remain. 14 are accepted, one is partly accepted, and one rejected part is set aside as out of scope. Every accepted finding cites `file:line` evidence, and the main citations were re-checked by hand (`schemas/chat.py:39`, `schemas/emergency.py:322`, `SosController.kt:92-98`, `services/chat.py:644-661`, the web `auth/route.ts:197-202`, `docker-compose.dev.yml:104`, `emergency_sos.py:294`, and `auth.py:1093-1101`).

## Red Team Findings

### Finding 1: The relative attachment URL fails `AttachmentDTO`, and the "key appears in a message" check lets users plant foreign keys (Critical)
**Reviewers:** Security, Assumption, Scope (also raised by Failure)
**Location:** Contract C6; Phase 4, section 4; Phase 5, section 3; Phase 6, step 2
**Flaw:**
- `AttachmentDTO.url` must match `^https?://` (`schemas/chat.py:39`). That DTO is used for uploads, for listing messages and for the send body, so a relative URL makes those return 500 or 422.
- REST `send_message` stores any attachment `id` it is given (`conversations.py:504-526`, `services/chat.py:1129`). A user could therefore plant someone else's key in a conversation they belong to and read the image.
- Web uploads send no `conversation_id` (`ChatWindow.tsx:28-34`).
- The app joins `HEALTHOS_BASE_URL` (which ends in `/`) with `/v1/...`, giving `//v1/...` and a 404.
- The Coil caches are cleared only from `onSignedOut`.

**Disposition:** Accept.
**Applied:**
- Client input stays `https`-only. On read, the server builds `url` from a validated `chat-images/` id.
- The GET route authorizes from the key itself: a scoped key must name this conversation, and for a legacy key the uploader must be a current member.
- `send_message` checks attachment ownership on both the REST and WebSocket paths.
- Web uploads send `conversation_id`.
- The web sanitizer accepts only an exact path regex.
- The app resolves image URLs with `HttpUrl.resolve`.
- The image loader is cleared through `UserDataCleanup`.

### Finding 2: Signing out during an SOS still sends zero SMS, and the keep flag lives only in memory (High)
**Reviewers:** all four
**Location:** Phase 1, section 4
**Flaw:**
- `clearUserData()` still wipes the whole safety DataStore (`SosController.kt:97`, `SafetyPreferences.kt:176`), and the dispatcher reads contacts only after the location wait.
- An in-memory `clearAfterDispatch` flag dies with the process, while the event itself is persisted.
- When another user signs in, `restore()` could text that user's contacts.

**Disposition:** Accept.
**Applied:**
- When dispatch starts, the contacts, user name, share URL and `ownerUserId` are copied into the `SosEvent`.
- A persisted `clearAfterDispatch` flag defers the whole cleanup until the dispatch ends.
- When a different user signs in, the event is cleared.
- The profile refresh is skipped when the session user is not the event's owner.

### Finding 3: Recording QUEUED before the radio call opens a window where an SMS is lost (High)
**Reviewer:** Failure
**Location:** Phase 1, section 6
**Flaw:** If the process dies between the commit and `sendMultipartTextMessage`, resume skips the row, because it only resends PENDING rows (`SosDispatcher.kt:89`).
**Disposition:** Accept.
**Applied:** Only `partCount` is recorded before sending, and `launch` stays PENDING. QUEUED is recorded after the call returns, as it is today.

### Finding 4: SOS email changes for #5 and #17 make replays return 500, may freeze Core or send duplicates, and undo the intended "no claim" rule (High)
**Reviewers:** Failure, Assumption, Scope
**Location:** Phase 4, sections 1 and 2
**Flaw:**
- `SosDeliveryStatus` only allows `queued` and `unavailable` (`schemas/emergency.py:322`), so storing `sent` makes `previous_result` fail with 500. Nothing reads that value anyway.
- `deliver` is sync (`emergency_sos.py:294`). Writing the async Redis value from the threadpool fails, and making `deliver` async would block the event loop.
- Retrying after the DATA command can send the same email twice.
- The unavailable path would claim the event for 24 h and share the burst bucket of 3 per 10 minutes.

**Disposition:** Accept.
**Applied:**
- The replay cache is not overwritten. The real outcome goes to the log and audit only.
- `deliver` stays sync, using `time.sleep` backoff in the threadpool.
- Only failures before DATA are retried (connect, starttls and login).
- The unavailable path uses its own 10-minute `SET NX` audit-dedupe key and its own rate key, and claims nothing.

### Finding 5: Trusting `172.16.0.0/12` lets any LAN client spoof `CF-Connecting-IP` (High)
**Reviewers:** Security, Failure, Assumption
**Location:** Phase 3, section 4
**Flaw:** Core is published on `0.0.0.0:8000` (`docker-compose.dev.yml:104`). The tunnel and LAN clients therefore reach the container from the same bridge-gateway peer, and no CIDR value can tell them apart.
**Disposition:** Accept. The fix depends on the network setup, so it needs an owner decision.
**Applied:** See the validation answer for the setup the owner chose. In every case, Phase 3 adds a verification step that logs the peer address Core actually sees through the tunnel.

### Finding 6: Only the card BFF forwards the client IP, it forwards client-supplied headers, and the card page goes back out through Cloudflare (High)
**Reviewers:** Security, Assumption
**Location:** Phase 5, section 1; Phase 3, section 1
**Flaw:**
- `coreProxy` and the auth fetches send no IP (`core-api-proxy.ts:317-324`), so every web user lands in one bucket. That includes the new limit of 5 per minute on reset.
- The card route copies inbound XFF verbatim.
- The `getPublicEmergencyCard` fetch goes to `NEXT_PUBLIC_APP_URL`.

**Disposition:** Accept.
**Applied:**
- A single BFF helper resolves the client IP, using the right-most untrusted XFF entry. It sets `X-Forwarded-For` on every Core call and drops inbound copies.
- The server component calls Core through `CORE_API_URL`.
- The auth BFF routes and `core-api-proxy.ts` are added to Phase 5.

### Finding 7: Web reset sends MFA users to a login page that cannot finish TOTP, and the reset BFF returns raw tokens to JavaScript (High)
**Reviewers:** Security, Assumption
**Location:** Phase 5, section 2
**Flaw:**
- The password-login BFF returns 502 when an answer has no token (`auth/route.ts:197-202`).
- `reset-password/route.ts:63-67` passes Core's tokens to the browser unchanged.

**Disposition:** Accept.
**Applied:**
- The reset BFF strips tokens and sets cookies the same way verify-otp does.
- When MFA is required, `ForgotPasswordForm` completes TOTP itself through the existing `/api/v1/auth/login/mfa` BFF route.
- The `LoginForm` MFA gap already exists, is outside the 21 findings, and is listed in Out of scope.

### Finding 8: Changing `verify-otp`'s response model to `AuthLoginResponse` would make reset and delete OTPs return 500 (High)
**Reviewer:** Scope
**Location:** Phase 3, section 2
**Flaw:** Some `verify-otp` answers return `OtpVerifiedResponse` (`auth.py:1181,1200`), which `AuthLoginResponse` does not allow.
**Disposition:** Accept.
**Applied:**
- Only `/reset-password` switches to `AuthLoginResponse`.
- `verify-otp` documents its 200 response as a union of `OtpVerified`, `AuthToken` and `MfaLoginRequired`.
- A contract test checks that `reset_token` appears in the spec.

### Finding 9: The SSE concurrency slot leaks on early raises, and emergency messages are not exempt (High)
**Reviewers:** Failure, Assumption, Scope
**Location:** Phase 4, section 5
**Flaw:** If the stream raises a 403, 413 or 415 before the generator starts, its `finally` never runs. With a limit of 1 per user (`config.py:151`), that user gets `AI_BUSY` until a restart.
**Disposition:** Accept.
**Applied:**
- The slot is taken right before `StreamingResponse`, inside a try that releases it on any exception.
- Emergency messages skip the guard.
- New test: a 413 followed by a normal message returns 200.

### Finding 10: Unfriend under D4 can be undone with `/accept`, hides the history, and re-friending does not restore it (High)
**Reviewers:** Security, Assumption, Scope
**Location:** Phase 4, section 7; decision D4
**Flaw:**
- `accept_conversation` has no friendship check (`services/chat.py:644-661`).
- The list and get paths filter on `is_accepted` (`:426`, `:477`).
- `friends.py` never touches direct conversations.

**Disposition:** Accept. The owner's decision on D4 changes; see Validation.

### Finding 11: Reset changes the password before the MFA check (Medium); OAuth skips TOTP (Medium, rejected)
**Reviewer:** Security
**Location:** Phase 3, section 2
**Flaw:** For an MFA user, someone who controls the mailbox can still replace the password and revoke every session (`auth.py:1399-1403`).
**Disposition:** Accept the reset part.
**Applied:** For an MFA user, the new hash is held in Redis with the MFA challenge and applied only when `/login/mfa` succeeds. Contract C2 for clients is unchanged.
**OAuth part:** Rejected for this plan. It is a separate bypass outside the 21 findings, and it is recorded in Out of scope as a follow-up.

### Finding 12: Token refresh edge cases for #12 and #14 (Medium)
**Reviewers:** Security, Scope
**Location:** Phase 2, section 2; Phase 3, section 3
**Flaw:**
- `expire()` still clears the tokens of a newer session (`TokenAuthenticator.kt:41,52-56`).
- During the grace window, a replay revokes the legitimate successor token, and that can repeat across the chain.
- The "existing test clock helper" the plan relies on does not exist.

**Disposition:** Accept.
**Applied:**
- Add `clearIfCurrent`.
- During the grace window, issue a sibling token without revoking the successor, require the same user agent, and persist a one-use grace marker.
- Tests monkeypatch `refresh_tokens._utc_now`.

### Finding 13: The immediate SOS email flush delays the contact-refresh SMS, has no time limit, and sends stale incidents first (Medium)
**Reviewers:** Failure, Scope
**Location:** Phase 1, sections 1 and 2
**Flaw:**
- The flush runs before the refresh step (`SosDispatcher.kt:46-68`) and shares a mutex with the leaderboard.
- When the stale rule from D1 drops an event, its outbox row stays live for 24 h.

**Disposition:** Accept.
**Applied:**
- The flush moves after the refresh step and runs under `withTimeoutOrNull(10 s)`. Cancellation is re-thrown.
- When `dropStale` drops an event, it deletes that event's `sos.email` row.

### Finding 14: Presence has a silent offline path in `send_to_ws` (Medium)
**Reviewer:** Scope
**Location:** Phase 4, section 6
**Flaw:** `handlers.py:199` removes the last socket without broadcasting. Of the six call sites, the plan covers two.
**Disposition:** Accept.
**Applied:** The offline broadcast moves inside `ConnectionManager`, so every path uses it. All six call sites are listed.

### Finding 15: Scope beyond what #4 and #11 ask for (Medium)
**Reviewer:** Scope
**Location:** Phase 1, section 3; C5; Phase 4, section 3; Phase 2, section 3
**Flaw:**
- The review asked #4 to either drop old fixes or label them. The plan does both and adds C5 on the server and in the contract.
- The #11 settings banner only helps on API 31-32. The demo runs on a Pixel 8 Pro.

**Disposition:** Partly accepted.
- #11: The banner is dropped. When `canScheduleExactAlarms()` is false, the alarm falls back to an inexact one.
- #4: The scope depends on the owner and is asked in Validation.
