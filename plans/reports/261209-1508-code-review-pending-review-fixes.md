# Code review: pending changes on fix/codebase-review-fixes (2026-12-09)

Three fresh-context reviewers read the uncommitted app, backend and web changes against
[the plan](../261209-0236-codebase-review-fixes/plan.md). Every finding below was checked against
the source before it was fixed; the fixes were then committed with the rest of the work.

## Fixed

| Area | Finding | Fix |
|------|---------|-----|
| App | A sign-out cleanup postponed behind a running SOS was lost on account switch and on the stale path, leaving the previous account's contacts and card on the phone | A different account's sign-in clears without deferring; stale postponed events run the cleanup and are dropped |
| App | Stuck-send age counted from arming, so a countdown resumed late could be closed mid-send | Age counts from `dispatchStartedAtMs` |
| App | The image client had its own token authenticator, so concurrent 401s refreshed twice | One singleton authenticator |
| App | Any same-origin `/v1/` URL got the session token | Only `/v1/conversations/{id}/attachments/...` |
| App | A resend kept the first attempt's SMS reports; a countdown armed while signed out was cleared when the same user signed back in | Reports reset on resend; an ownerless event is not foreign |
| Backend | The AI stream slot leaked when the client left before the first chunk | Released from the response as well, once |
| Backend | A retried message stored before an unfriend got 403 | Idempotent replay runs before the friendship gate |
| Backend | MAIL FROM / RCPT TO refusals were treated as maybe-sent | Classified as pre-DATA (retryable) |
| Backend | A failed unavailable-path audit was deduped away; delivery audit errors were logged at debug | Dedupe mark removed on failure; warning log |
| Backend | OpenAPI: attachment route documented JSON; upload's required `conversation_id` undocumented | Documented image bytes and the requirement |
| Docs | `TRUSTED_PROXY_CIDRS` was said to be set in `.env.master`, which the renderer ignores | Doc corrected |
| Web | `login/mfa`, `verify-otp` and `reset-password` set session cookies but were CSRF-exempt (login CSRF) | Removed from the exempt list; exact-match entries |
| Web | BFF limiter keyed on the client-written left-most XFF; availability checks sent no visitor IP; prod compose published port 3000 on all interfaces | `visitorIp`, forwarded headers, loopback bind |
| Web | Non-IP header values accepted; `Content-Length` passed through; card fetch had no timeout | `net.isIP`, header dropped, `fetchWithTimeout` |

## Verification

- Android: `testDebugUnitTest` for the safety, network, auth and meds packages passed.
- Backend: focused suites and `tests/contracts` passed (OpenAPI no-drift included). `test_response_schema.py` (8 tests) needs Postgres, as before.
- Web: `tsc --noEmit` and eslint on touched files are clean; 18 focused Vitest files (273 tests) passed. `core-api-proxy.test.ts` "rejects cross-origin requests with 403" fails as it did before: it sends a GET, which the guard never checks.

## Not fixed

- Web: after the reset ticket is consumed, an expired TOTP challenge leaves the form on the MFA step with only "back to login".
- The card fetch still sends Node's default user agent to Core's access log.

## Unresolved questions

1. The direct-chat friendship gate (D4) also blocks the stranger-request DM flow: `create_direct_conversation` still opens a chat with a non-friend, but neither side can send in it, even after accepting. Keep the gate as is (retire the stranger flow), or apply it only to pairs that were friends before?
2. Signing in as another account while the previous account's SOS is still sending now stops that send (as `clearForeignEvent` already did). Is that the intended behaviour?
