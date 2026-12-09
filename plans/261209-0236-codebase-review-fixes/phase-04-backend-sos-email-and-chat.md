---
phase: 4
title: "Backend SOS email and chat"
status: in-progress
priority: P1
effort: "6h"
dependencies: []
---

# Phase 4: Backend SOS email and chat

## Goal
SOS emails cannot hang and are retried without duplicates, the SOS endpoint cannot be used to flood the audit log, chat images load for members after a reload, the SSE AI stream has the same limits as the WebSocket path, and presence matches the server's real state.

Findings: #5, #17, #8 (backend side), #9, #15, #19 from [the review report](../reports/261209-0830-code-review-codebase-ultra.md).

## File ownership
Paths under `server/backend/`.
- Modify: `app/adapters/email_client.py`, `app/services/emergency_sos.py`, `app/api/v1/endpoints/emergency_sos.py`
- Modify: `app/api/v1/endpoints/conversations.py`, `app/services/chat.py`, `app/schemas/chat.py` (attachment response model), `app/ws/handlers.py`, `app/main.py` (disconnect block only), `app/api/v1/chat_ws.py` (disconnect block only), `app/services/friends.py` (read `are_friends` only; no write changes), `app/ws/presence.py`; read only: `app/services/ai_chat_stream.py` (`validate_request_attachments_ownership`)
- Read only: `app/core/rate_limit.py` (owned by Phase 3), `app/services/ai_chat_orchestrator.py` (reuse its limiter and guard; no edits), `app/adapters/storage.py`
- Tests: extend `tests/api/v1/test_emergency_sos_endpoint.py`, `tests/api/v1/test_conversations_upload_image.py`, `tests/api/v1/test_conversations_ai_endpoint.py`, `tests/api/v1/test_conversation_presence.py`, `tests/api/v1/test_friends_endpoints.py`

## Tasks & Steps

### 1. SOS email: timeout and retry (#5, server side only)
<!-- Red Team: replay 500, sync deliver, duplicate sends. Validation: server side only -->
1. `email_client.send_email` passes `timeout=SMTP_TIMEOUT_S` (15 s) to both `smtplib.SMTP(...)` calls.
2. Split `send_email` so the caller can tell a failure before the DATA command (connect, `starttls`, login) from one after it. `emergency_sos.deliver` stays sync (it runs in the threadpool) and retries a recipient up to 3 times with `time.sleep` back-off of 2 s and 8 s, only for failures before DATA. A failure during or after DATA, including `QUIT`, is logged as "maybe sent" and not retried.
3. Do not touch the stored idempotency result: it keeps `queued`, and `SosDeliveryStatus` is unchanged. The real outcome per recipient (sent, failed, maybe sent) goes to the log (no addresses) and to one audit row per event.
4. Tests: a stalled SMTP mock times out; a connect failure then success sends once; a failure after DATA is not retried; a replay of the same `client_event_id` after delivery still returns 200.

### 2. SOS "unavailable" path is bounded (#17)
<!-- Red Team: keep the documented no-claim rule and the SOS burst bucket -->
1. In `send_sos_alert`, when SMTP is not configured, keep today's rule that nothing is claimed. Before `_audit_alert`, take a separate key `emerg:sos:unavail:{user_id}:{client_event_id}` with `SET NX EX 600`; only the first call per event writes an audit row.
2. Add a separate per-user rate key for this path (for example 10 per 10 minutes) that does not share the real alerts' burst slot; over the limit, return the same "unavailable" answer without an audit row instead of 429, so the app's outbox settles.
3. Tests: the same id twice writes one audit row; many fresh ids write at most the per-user limit; after SMTP is configured, a retry of the same id still sends.

### 3. (Dropped) Location fix time in the SOS email
Validation made #4 app-only, so contract C5 and `location_at` are not added.

### 4. Chat images served to members (#8, contract C6)
<!-- Red Team: AttachmentDTO pattern; planted foreign keys; uploads without conversation_id -->
1. Keep client input `https`-only: `AttachmentDTO` as a request model keeps `pattern=r"^https?://"`. Add a response model (or a serialiser step) that sets `url` from a validated storage `id` when it starts with `chat-images/`, to `/v1/conversations/{conversation_id}/attachments/{id}`. Stored rows are not rewritten.
2. Upload: `conversation_id` becomes required on `POST .../attachments` (Phase 5 sends it from the web), so every new key is scoped `chat-images/{user}/{conversation}/{uuid}.{ext}`. The upload response uses the response model.
3. `send_message` (REST and WebSocket) calls `validate_request_attachments_ownership` so a client cannot attach a key it did not upload.
4. Add `GET /v1/conversations/{conversation_id}/attachments/{attachment_id:path}`: the caller must be a member (`assert_member`); a scoped key must name this conversation; a legacy key `chat-images/{user}/{uuid}` must appear in a message of this conversation and its uploader must be a current member. Reject `..` and any other prefix. Stream the object with its content type and `Cache-Control: private, max-age=3600`.
5. Keep `id` as the storage key, so vision loading (`load_vision_image_parts`) still works.
6. Tests: a member gets 200 with the bytes; a non-member gets 403/404; a key scoped to another conversation gets 404; a planted foreign key is refused at send; the messages list returns the API path; a `javascript:` url is still rejected on input.

### 5. SSE stream limits (#9)
<!-- Red Team: slot leak on early raise; emergency exemption -->
1. In `stream_message`, unless the message is classified as an emergency (`classify_by_rules`, as the WebSocket path does), call `ai_chat_orchestrator.get_rate_limiter().allow(user_id, max_per_minute=settings.ai_chat_user_rate_per_minute)` and return 429 `AI_RATE_LIMITED` when it fails.
2. After every validation (membership, attachments) and after the user message is persisted, and again only for non-emergency messages, acquire the orchestrator's concurrency guard right before building the `StreamingResponse`. Wrap everything from the acquire to the `return` in `try/except` that releases the slot and re-raises; the generator releases it in `finally`. Return 429 `AI_BUSY` when it is held.
3. Tests: the 11th message in a minute gets 429; an emergency message is never limited; two parallel streams for one user: the second gets 429; a rejected attachment (413) followed by a normal message returns 200.

### 6. Presence goes offline only with the last socket (#15)
<!-- Red Team: send_to_ws drops the last socket silently -->
1. Move the offline broadcast into `ConnectionManager`: `disconnect(ws)` returns `(user_id, went_offline)` and, when `went_offline`, schedules the `is_online=False` broadcast itself, so every path uses it.
2. Update all six call sites: `ws/handlers.py:199` (`send_to_ws`), `main.py:348` and `:356`, `chat_ws.py:195` and `:206`, and `tests/test_chat_offline_store_and_forward.py:185`. Remove the per-caller broadcasts so none is sent twice.
3. Test: two sockets for one user, close one: no offline frame; close the second: one offline frame; a send failure on the only socket sends one offline frame.

### 7. Unfriend and the direct chat (#19, decision D4)
<!-- Validation: gate direct chats on friendship; acceptance flags unchanged -->
1. Do not change `is_accepted`. For `type=direct` conversations, require `friends.are_friends(a, b)` for: sending a message (REST and WebSocket; `CHAT_FORBIDDEN` otherwise, which `DmOutboxHandler` already treats as "unfriended"), sharing presence in `ws/presence.py`, and the new attachment route. Reading history stays allowed.
2. Tests: after unfriend, presence frames stop, a DM returns 403 `CHAT_FORBIDDEN`, `/accept` does not reopen it, and the history is still listed; after re-friending, DMs work again with no other step.

## Verification
- From `server/backend`, through `ak host gate --`: `pytest tests/api/v1/test_emergency_sos_endpoint.py tests/api/v1/test_conversations_upload_image.py tests/api/v1/test_conversations_ai_endpoint.py tests/api/v1/test_conversation_presence.py tests/api/v1/test_friends_endpoints.py tests/test_chat_ws_fanout.py tests/test_friends_flow.py` passes.
- `tests/contracts` will fail until Phase 7 updates `server/contracts/openapi/core-api.yaml`; that is expected here.
- The known pre-existing failure set does not grow.

## Success criteria
- [x] A stalled SMTP server cannot hold an SOS delivery for more than about 3 × 15 s per contact, a failure before DATA is retried, and no email is sent twice.
- [x] A replayed SOS request still returns 200.
- [x] The SOS endpoint without SMTP writes at most one audit row per event and a bounded number per user, and still claims nothing.
- [x] Chat images load through the API for members and are refused for others, including through a planted key.
- [x] The SSE endpoint enforces the per-minute and concurrency limits except for emergency messages, and a rejected request never holds the slot.
- [x] A user with two sockets is not shown offline when one closes.
- [x] After unfriending, presence and DMs stop and history stays readable; they resume when the users are friends again.

## Risk assessment
- The relative attachment URL changes what clients receive; Phases 5 and 6 render it. Old messages with legacy keys still load through the legacy rule.
- Requiring `conversation_id` on upload breaks an old web build; Phases 4 and 5 ship together.
- The concurrency guard is in-process; with more than one Core worker the limit is per worker. That matches the WebSocket path today.
