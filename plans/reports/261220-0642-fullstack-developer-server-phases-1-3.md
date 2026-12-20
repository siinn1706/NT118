# Server phases 1–3 implementation report (post-ultra-review remediation)

Plan: `plans/261219-1806-post-ultra-review-remediation/plan.md`. Scope: server, backend, infra, web BFF and ai-worker parts of phases 1, 2 and 3. Android files and `docs/backend-tunnel.md` were left alone as instructed. Nothing was committed.

**Outcome.** All three phases are implemented in the server scope. Every new and affected unit test passes. The OpenAPI drift and BFF route-mapping contract tests pass (27 of 27). The remaining backend-suite failures all need a live Postgres or Redis, which is not available on this machine, and the same tests fail at HEAD (see "Full-suite comparison").

## Phase 1: clinical PDF parity and BFF file streams

**Changed (backend)**
- `app/services/insights.py`
  - Adherence is now dose-weighted and based on `ReminderOccurrence` rows (cancelled doses excluded). It falls back to legacy reminders only when no occurrences exist.
  - BMI falls back to the profile's height and weight.
  - The new `has_data` / `sample_count` fields drive a "Không có dữ liệu" (no data) state.
  - New `get_hydration_summary`.
  - New `include_ai_summary` flag, so the PDF never triggers an AI call.
- `app/tasks/report_pdf.py`
  - The clinical header is always included. The emergency block and the active medication list are loaded only when `include_sensitive` is set.
  - Sections are filtered by `req.sections`.
  - Hydration is added to the report.
  - WeasyPrint runs with a deny-all `url_fetcher`.
- `app/templates/reports/i18n.py` and `health-report.html.j2`
  - Labels, units and alert messages are localized in en and vi.
  - vi numbers use a decimal comma.
  - The timestamp is shown in Asia/Ho_Chi_Minh time.
  - No raw codes are rendered.
- `app/services/upload_security.py`: new `stored_file_response_headers` helper. Only JPEG, PNG, WebP and PDF are served inline. Everything else is served as `application/octet-stream` with an attachment disposition. `nosniff` is always set.
- New streaming endpoints:
  - `GET /v1/users/me/export/{id}/file`
  - `GET /v1/appointments/{id}/assets/{asset_id}/file`
  - `GET /v1/appointments/{id}/prescription/assets/{asset_id}/file`
- `conversations.py`: the chat attachment endpoint now uses `read_object_with_meta`. A missing object returns 404, a storage error returns 503, and the MIME type is clamped to the allowed image types.

**Changed (web BFF)**
- New binary routes, all built on `coreFetchStream`:
  - `reports/export-pdf/[requestId]/file`
  - `users/me/export/[requestId]/file`
  - `appointments/[id]/assets/[assetId]/file`
  - `appointments/[id]/prescription/assets/[assetId]/file`
- `pickBinaryHeaders` always sets `nosniff`.
- New `src/lib/download-file.ts`.
- These callers now use `/file`: `PdfDownloadHandler`, the settings export link and `PrescriptionViewerDialog`.

**Tests**
- New `tests/services/test_report_pdf_parity.py`.
- New `tests/api/test_file_stream_proxies.py`.
- Updated `test_conversations_upload_image.py`.
- Web: a new describe block in `core-api-proxy.test.ts` and new `download-file.test.ts`.

**Skipped:** none. No web UI caller used the appointment-asset `/url` route; only the prescription dialog used `/url`, and it now uses `/file`.

## Phase 2: prod tunnel, BFF env and URL guardrails

**Changed**
- `app/core/config.py`: production and staging require an `APP_URL` that is https, public (not localhost, loopback, unspecified or IPv4-mapped loopback) and free of credentials. New setting `ws_smoke_user_id`.
- `ws_smoke_ticket.py`
  - The route moved to `/v1/ws/smoke-ticket`; it was previously mounted twice under `/v1/api/v1/...`.
  - The endpoint returns 403 if the configured secret is shorter than 32 characters, the comparison is `hmac.compare_digest`, the subject must be the UUID in `WS_SMOKE_USER_ID` and must never be the AI bot, and tickets last 30 seconds.
- `infra/docker/ws-corebe-smoke/ws-corebe-smoke.py`: uses the new path. It expects `CHAT_FORBIDDEN` and close code 4003 on the chat socket, and sends `{"event":"client:hello"}`.
  - The plan said `{"type":"client:hello"}`, but the real protocol uses an `event` key, so I followed the source.
- `docker-compose.prod.yml`
  - `APP_URL` is required for migrate, core-be and queue-worker; queue-beat inherits it.
  - ai-worker gets `AI_ALLOWED_IMAGE_HOSTS` (default `minio:9000`) and `extra_hosts: host.docker.internal:host-gateway`.
  - frontend gets `TRUST_PROXY: "1"`.
- `render-env.mjs`
  - The `queue-worker` target and its aliases are removed.
  - `WS_SMOKE_SECRET` and `WS_SMOKE_USER_ID` are added.
  - Production checks now cover:
    - `APP_URL` must be https and must not be localhost.
    - `TRUST_PROXY` must be 1.
    - The WS smoke probe must be isolated: secret of at least 32 characters plus a UUID user.
    - `AI_PROXY_BASE_URL` must be reachable from the container (checked only when ai-worker is a target).
  - Mobile Expo checks run only for `--target mobile`.
  - OAuth client secrets are required only when the matching client ID is set.
  - The default App Links package is now `vn.uit.healthos`.
- `.env.master.example`: package `vn.uit.healthos`, new `WS_SMOKE_SECRET=` and `WS_SMOKE_USER_ID=`, and production guidance for `APP_URL`, `TRUST_PROXY` and `AI_PROXY_BASE_URL`.
- Dead queue-worker consumers removed:
  - the `queue-worker-service` block in `docker-compose.dev.yml`
  - two lines in `validate_docker_ready.ps1`
  - the usage text in `sync-env.*` and `check-env.*`
- `assetlinks.json` route: default package is now `vn.uit.healthos`, matching `applicationId` in `app/build.gradle.kts`.
- HIBP range proxy
  - Core: new `rate_limit_pwned_check` (60 per minute per IP).
  - BFF: forwards `visitorIpHeaders` and passes Core's 429 and `Retry-After` through instead of returning 502.
- Contracts
  - `core-api.yaml`: entries synced for the three new `/file` paths and the smoke-ticket path move.
  - `bff-api.yaml`: added the HIBP range, avatar, meal image, public emergency card and the four `/file` routes.
  - `bff-api.yaml` did not parse as YAML at HEAD (unquoted `:` in descriptions). I quoted those scalars so the file parses again.

**Tests**
- `render-env.test.mjs` now has 36 tests: 8 new and 3 adjusted.
- New `tests/ws/test_ws_smoke_ticket.py`.
- New config tests in `test_production_config_validation.py`.
- An HIBP 429 test in `test_auth_check_password_breach_gone.py`.
- Web: new `range/[prefix]/route.test.ts` and an updated assetlinks test.

## Phase 3: auth, restore, health sync, chat and AI hardening

**Account restore and OTP**
- `core/security.py`
  - New `create_restore_ticket`: `typ="restore_ticket"`, a `jti`, valid for 15 minutes. Every access endpoint rejects it.
  - `get_current_user_for_restore` accepts either a restore ticket or an access token. Both need a `jti` that is not blacklisted, and neither may predate `tokens_invalidated_at`. It returns `(user, claims)`.
- `auth.py`
  - `_issue_auth_token` is now the single gate. A soft-deleted account gets 403 `ACCOUNT_PENDING_DELETION` with `restore_ticket` and `purge_at` in `details`, or `ACCOUNT_DELETED` once the purge date has passed.
  - Work done during identity proof (consumed OTP or recovery code, a new password from reset) is committed before the 403 is raised.
  - MFA accounts receive the challenge first. The ticket is only minted after `/login/mfa` succeeds. OAuth flows return `restore_requires_mfa` instead of a ticket.
  - The gate covers login, `login/mfa`, `verify-otp` login, `verify-otp` signup (which returned a 500 before), reset-password, `/token`, mobile handoff and mobile redeem.
- `users.py` `POST /me/restore`
  - Checks `purge_at`.
  - Blacklists the ticket's `jti` before committing (returns 503 if Redis fails).
  - Moves `tokens_invalidated_at` forward.
- `refresh_tokens.py`: both rotate branches raise `RefreshTokenError` when the account is soft-deleted or the session was created before the token cutoff.
- `services/otp.py`
  - `otp_hash_matches` uses `hmac.compare_digest`.
  - Wrong codes are counted in Redis under `auth:otp:attempts:{purpose}:{email}` (INCR, then EXPIRE on the first failure), keyed on the lower-cased email.
  - Both `verify-otp` and `DELETE /users/me` use the counter. It is cleared when a new code is requested and on success.

**Health sync (`health_sync.py`)**
- New `METRIC_TYPE_TO_HC_RECORD_TYPE` map.
- Each chunk and the deletion step run inside `begin_nested()`.
- When a chunk fails, the tokens for its record types stay where they were. A failed deletion, or an unmapped metric type in a failed chunk, freezes every token.
- Deletions now target `_derived_source(device)` instead of the hard-coded Health Connect source.

**Chat**
- Self-removal from a group now returns a `ConversationDTO` reloaded by primary key. The endpoint always calls `leave_user_room` and skips the broadcast when no members remain.
- `chat_rest`
  - The list endpoint now commits.
  - POST create is rate-limited.
  - Reaction, pin and unpin map not-found to 404 (`ChatMessageNotFound`, a `ValueError` subclass) and other `ValueError` / `PermissionError` cases to 403.
- Reaction and pin inserts use a savepoint and absorb `IntegrityError` from concurrent duplicates.

**WebSocket (`auth_first_frame.py`)**
- A `jti` is now required.
- If the revocation store errors or times out, the socket closes with code 1013 and `AUTH_UNAVAILABLE` (fail closed).
- `_reject` takes a `close_code` keyword argument.
- New `tests/ws/conftest.py` supplies an in-memory revocation store for all WS tests.

**ai-worker**
- `llm_proxy_service.py`: the exercise schema is now `{"suggestions": [...]}`. Both the envelope and a bare array are parsed.
- `image_loader.py`
  - Redirects are resolved with `urljoin` and re-validated.
  - IPv4-mapped IPv6 addresses are unwrapped before the private-range check.
  - The TCP connection is pinned to the validated IPs through a custom `httpcore` network backend. The hostname is kept for the Host header, SNI and certificate checks, and `verify=True` is unchanged.
  - The replacement is guarded, so a renamed pool attribute in a future httpx release fails loudly instead of silently unpinning.
- `requirements.txt` now pins `httpcore==1.0.9`.

**Tests**
- New:
  - `tests/api/test_account_restore_lifecycle.py` (14)
  - `tests/api/test_otp_security.py` (7)
  - `tests/services/test_health_sync_savepoint.py` (7)
  - `tests/api/test_group_self_remove.py` (3)
  - `tests/api/test_chat_rest_hardening.py` (11)
- WS fail-closed, revoked-ticket and missing-`jti` cases were added to `test_ws_single_accept.py`.
- ai-worker: envelope and rejection tests, plus tests for IPv4-mapped addresses, relative redirects and DNS rebinding.
- Existing fakes were updated for the new behaviour:
  - `test_auth_request_otp.py`: the fake Redis gained `incr` and `expire`.
  - `test_phase01_hardening.py`: the Redis stub gained `get` and `delete`.
  - `test_auth_bff_token_exchange.py`: now asserts the restore ticket.
  - `test_production_config_validation.py`: the base kwargs gained `log_format=json`. This also fixes a test that already failed at HEAD.

**Skipped:** none. The `AI_ALLOWED_IMAGE_HOSTS` compose change was done in phase 2.

## Verification

- **Backend, targeted:** 167 + 11 passed. This covers the new suites, auth, OTP, refresh, restore, WS single-accept, smoke ticket, health sync and HIBP.
- **Backend contracts** (`tests/contracts`, including OpenAPI no-drift and BFF route mapping): 27 passed.
- **Backend, full suite (current tree):** 1035 passed, 124 failed, 176 errors, 2 skipped. Every failing or erroring test sits in a suite that needs a live Postgres or Redis (`socket.gaierror` / connection errors). See the comparison below.
- **ai-worker:** 115 passed.
- **Node:**
  - `render-env.test.mjs`: 36 passed.
  - `start-queue-worker.test.mjs`: 3 passed.
  - `check-env-examples.test.mjs`: 6 passed.
  - `check-env-examples.mjs`: OK.
- **Frontend:**
  - Targeted vitest: 111 passed, 1 failed. The failure already exists at HEAD (see concerns).
  - `tsc --noEmit`: clean.
  - `eslint` on all touched files: clean.
  - `lint:no-legacy-host`: OK.
- **Not run:** Gradle and Android tests, as instructed. Notification service tests, because that service was not touched.

### Full-suite comparison (no live Postgres or Redis)

I exported HEAD and the current tree into the scratchpad without `.env` files and ran the same command on both: `pytest --timeout 120 --ignore=tests/ws`.

| Tree | Failed | Errors | Passed | Skipped |
|---|---|---|---|---|
| HEAD | 135 | 125 | 812 | 118 |
| Current | 134 | 125 | 908 | 118 |

- **Same failures apart from one.** The failing sets are identical except for random UUIDs in parametrized test IDs. The one difference is `test_node_env_production_accepts_complete_production_config`, which failed at HEAD and now passes.
- **Why they fail.** All of these failures come from missing Postgres or Redis: the `requires_auth` and contract tests hit the fail-closed Redis rate limiter, and the DB suites error on connect.
- **Why `tests/ws` is excluded.** In that environment, `test_ws_auth_success_receives_server_hello` hangs after authentication succeeds, inside connection or presence handling. It hangs at HEAD as well.
- **WS suites in the repo environment.**
  - `test_ws_single_accept.py` (including the new fail-closed tests) and `test_ws_smoke_ticket.py` pass.
  - `test_authz_cross_user_ws.py` and `test_presence_broadcast.py` need Postgres.
- **Tests skipped because Postgres/Redis is unavailable.** These are the suites behind the failures and errors above. Most numerous:
  - `test_authz_cross_user.py`
  - `test_conversations_group.py`, which includes `test_remove_group_member_self_remove_equals_leave` (covered without a database by the new `test_group_self_remove.py`)
  - `test_health_sync_integration.py`
  - the medication, meal, friends, subscription, RBAC, leaderboard and admin suites
  - `test_chat_ws_fanout.py`
  - `test_chat_offline_store_and_forward.py`
  - `test_seed_admin_idempotent.py`
  - `tests/ws/test_authz_cross_user_ws.py`

## Docs that need updating (not edited by me)

`docs/backend-tunnel.md`, and the deploy notes wherever they live, should say:
1. Production now requires `APP_URL` to be a public `https://` origin. Core startup and `render-env --prod` both refuse localhost, http, IP-loopback and credentialed URLs.
2. Frontend `TRUST_PROXY=1` is required in production; compose now sets it.
3. In production, `AI_PROXY_BASE_URL` must be `http://host.docker.internal:20128/v1`. Compose adds `host.docker.internal:host-gateway` to ai-worker.
4. ai-worker reads `AI_ALLOWED_IMAGE_HOSTS` (default `minio:9000`).
5. The WS smoke probe needs `WS_SMOKE_SECRET` (at least 32 characters) and `WS_SMOKE_USER_ID` (the UUID of an isolated synthetic user that is never the AI bot). The path is now `GET /v1/ws/smoke-ticket` (previously `/v1/api/v1/ws/smoke-ticket`). Leave both empty to disable the endpoint.
6. The `queue-worker` render target was removed (`sync-env` / `check-env` no longer accept it), and so was the experimental `queue-worker-service` in compose dev.
7. The default Android App Links package is `vn.uit.healthos`.
8. OAuth client secrets are required only for providers whose client ID is set. `EXPO_PUBLIC_*` keys are validated only with `--target mobile`.
9. Auth contract: a soft-deleted account's sign-in returns 403 `ACCOUNT_PENDING_DELETION` with `details.restore_ticket` (single-use, 15 minutes), or `restore_requires_mfa`, or `ACCOUNT_DELETED` once the purge date has passed. `POST /v1/users/me/restore` takes the ticket as its Bearer token. The web and Android restore UI still has to be wired; the plan already treats that as a separate client follow-up.
10. WS first-frame auth now closes with code 1013 `AUTH_UNAVAILABLE` when Redis is unavailable, so clients should retry with backoff.

## Open concerns

- **Frontend failure already present at HEAD.** `core-api-proxy.test.ts` › "rejects cross-origin requests with 403 before reaching Core" sends a GET. `assertSameOrigin` only guards mutating methods (since commit `fd8379e`), so the GET reaches the fetch mock and returns 503. I did not touch the guard or that test.
- **`check:no-direct-core` already fails at HEAD:** `lib/oauth/session-helpers.ts:29` (pattern "template /v1/"). That file is untouched.
- **ai-worker reaches into httpx internals.** `_PinnedTransport` replaces `HTTPTransport._pool`, because httpx 0.28 has no public hook for the network backend. If that attribute disappears, the transport raises instead of silently unpinning, and the rebinding test covers it.
- **Pyflakes warnings already present at HEAD:** unused imports in `conversations.py`, `insights.py` and `report_pdf.py`. I left them.
- **The WS suite hung at HEAD without Redis.** The new `tests/ws/conftest.py` fixes that.
