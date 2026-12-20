---
phase: 3
title: "Backend Auth/Restore, Health Sync, Chat & AI Worker Hardening"
status: pending
priority: P1
effort: "1.5d"
dependencies: [1]
---

# Phase 3: Backend Auth/Restore, Health Sync, Chat & AI Worker Hardening

## Goal

Đóng toàn bộ lỗi bảo mật, giao dịch cơ sở dữ liệu và độ tin cậy phía server: sửa vòng lặp khôi phục tài khoản 30 ngày & bộ đếm OTP Redis (`U7`), cô lập savepoint cho Health Connect sync (`U11`), sửa lỗi 500 tự rời nhóm chat (`U12`), sửa commit/rate-limit/exception của `chat_rest.py` (`U13`), tương thích `json_object` cho AI gợi ý bài tập (`U14`), chuyển WS `ws_ticket` sang fail-closed (`U17`), và vá DNS-rebinding/redirect tương đối trên `ai-worker` (`U18`).

## Findings Addressed

- **`U7` (High)**: `server/backend/app/api/v1/endpoints/users.py:431-550`, `endpoints/auth.py:381-1531`, `services/refresh_tokens.py:181-258`, `core/security.py:211-297` — tài khoản `deleted_at != None` bị khóa khỏi `/v1/users/me/restore` qua password/OAuth trong khi OTP login, MFA login, password reset và refresh token rotation bỏ qua `deleted_at`; `verify-otp` so sánh hash bằng `!=` và thiếu giới hạn số lần thử trong Redis khi ghi bảng `EmailOtp` thất bại.
- **`U11` (High)**: `server/backend/app/services/health_sync.py:56-59, 309-396` — `_upsert_chunk` không dùng `db.begin_nested()` gây `InFailedSqlTransactionError` 500, đẩy tiến `next_changes_tokens` bất chấp lỗi chunk, và `_apply_deletions` gán cứng `HEALTH_CONNECT`.
- **`U12` (High)**: `server/backend/app/services/chat.py:926-971`, `endpoints/conversations.py:1182-1211` — tự rời nhóm qua `DELETE /members/{self}` trả `None` khiến `dto.model_dump` văng 500 sau khi commit DB và bỏ sót `ws_manager.leave_user_room`.
- **`U13` (Medium)**: `server/backend/app/api/v1/chat_rest.py:65-109, 326-412` — `GET /v1/chat/conversations` thiếu `await db.commit()`, `POST /v1/chat/conversations` thiếu `rate_limit_conversation_create`, reaction/pin thiếu xử lý `PermissionError` & `IntegrityError` và trả `400` thay vì `403`.
- **`U14` (Medium)**: `server/services/ai-worker/app/services/llm_proxy_service.py:630-692` — `complete_json` ép `response_format={"type": "json_object"}` mâu thuẫn với kiểm tra `isinstance(suggestions, list)`.
- **`U17` (Medium)**: `server/backend/app/ws/auth_first_frame.py:107-118` — kiểm tra thu hồi `ws_ticket` fail-open (`revoked = False`) khi Redis lỗi/timeout.
- **`U18` (Medium)**: `server/services/ai-worker/app/services/image_loader.py:41-52, 109-148` — DNS-rebinding TOCTOU giữa `_resolve_safe_ips` và `httpx.Client.stream` + thiếu `urljoin` cho redirect tương đối.

## Pre-Execution Scout Pass (--deep)

- [x] Chạy `git grep -n "get_current_user_for_restore\|ACCOUNT_PENDING_DELETION\|create_access_token" server/backend/app/` để kiểm tra toàn bộ caller của luồng khôi phục tài khoản.
- [x] Chạy `git grep -n "remove_group_member\|leave_group" server/backend/app/ server/backend/tests/` để xác nhận mọi caller và test liên quan.
- [x] Kiểm tra `server/services/ai-worker/tests/test_llm_proxy_service.py` và `server/services/ai-worker/tests/test_image_loader_security.py` trước khi chỉnh sửa `ai-worker`.

## Thiết kế & Quyết định kỹ thuật

1. **Khôi phục tài khoản 30 ngày & bảo mật OTP (`U7`) `[RT#5]`**:
   - Thêm helper `create_restore_ticket(user_id: uuid.UUID, expires_minutes: int = 15)` trong `core/security.py` phát JWT có **`"typ": "restore_ticket"`** (ghi đè đúng claim RFC 7519 `"typ"`, tuyệt đối **không** dùng `"type"`, để `decode_token_with_type(..., expected_type="access")` luôn từ chối `[RT#5]`) và `jti`.
   - Cập nhật `get_current_user_for_restore` chấp nhận JWT `"typ" == "restore_ticket"` (hoặc access token chưa bị `tokens_invalidated_at` / blacklist vô hiệu hóa) và từ chối token đã vượt `tokens_invalidated_at` cho mọi access token thông thường.
   - Trong `POST /v1/users/me/restore` (`users.py:513-548`): kiểm tra `user.purge_at is None or user.purge_at > now`, sau khi khôi phục thành công **bắt buộc blacklist `jti` của `restore_ticket`** (dùng một lần) và cập nhật `tokens_invalidated_at` sạch sẽ `[RT#5]`.
   - **Thứ tự MFA trước `restore_ticket` (`[RT#5]`)**: Trên `POST /v1/auth/login`, `POST /v1/auth/token`, `POST /v1/auth/mobile-oauth/handoff` & `/redeem`, và `POST /v1/auth/verify-otp (purpose="login")`: khi `user.deleted_at is not None`:
     - Nếu quá hạn 30 ngày (`purge_at <= now`), trả `403 ACCOUNT_DELETED`.
     - Nếu tài khoản bật MFA (`user.mfa_enabled == True`), yêu cầu vượt qua thử thách MFA (`POST /v1/auth/login/mfa`) **trước** rồi `login/mfa` mới trả `403 ACCOUNT_PENDING_DELETION` kèm `details: {"restore_ticket": <jwt>, "purge_at": <iso>}` (tuyệt đối không phát `restore_ticket` trước khi qua TOTP). Nếu chưa bật MFA, trả ngay `403 ACCOUNT_PENDING_DELETION` kèm `restore_ticket` (không bao giờ phát `access_token` / `refresh_token`). Cũng bắt `UserPendingDeletion` trong `verify-otp (purpose="signup")` (`auth.py:1375-1399`) để trả `403` thay vì `500`.
   - Trên `POST /v1/auth/reset-password`: kiểm tra `user.deleted_at is not None` **trước** `redis_getdel_compat` (hoặc `await db.commit()` lưu mật khẩu mới xong mới trả `403 ACCOUNT_PENDING_DELETION` không phát phiên) để không làm mất mật khẩu lẫn cháy `reset_token` do rollback tự động của `get_db_context` `[RT#5]`.
   - Trên `services/refresh_tokens.py:rotate_refresh_token`: kiểm tra `user.deleted_at is not None` và `tokens_invalidated_at` ở **cả hai nhánh** — nhánh grace-window 30s (`lines 172-209`) lẫn nhánh chuẩn (`lines 225-260`) — và ném đúng `RefreshTokenError` hiện có (đã được bắt tại `auth.py:1654-1667`, không dùng `RefreshTokenRevokedError` không tồn tại `[RT#5]`).
   - Trong `auth.py:verify_email_otp` và `users.py:soft_delete_account`: thay `!=` bằng `hmac.compare_digest(stored_hash, submitted_hash)`, duy trì bộ đếm thử sai nguyên tử trong Redis (`INCR` + `EXPIRE` khi `count == 1` trên `auth:otp:attempts:{purpose}:{email}`) cho **cả hai** endpoint `verify-otp` và `DELETE /v1/users/me`, và **xóa key `auth:otp:attempts:{purpose}:{email}`** trong `request_otp` khi cấp OTP mới lẫn khi xác minh thành công `[RT#5]`. *(Ghi chú phạm vi: Phase 3 hoàn thiện hợp đồng Core API + OpenAPI cho `restore_ticket`; nối UI khôi phục trên Web OAuth callback/login và Android là hạng mục client nối tiếp riêng).*
2. **Savepoint & `changes_token` an toàn trong `health_sync.py` (`U11`) `[RT#6]`**:
   - Khai báo bảng ánh xạ tường minh `METRIC_TYPE_TO_HC_RECORD_TYPE` từ `MetricTypeEnum.value` sang khóa PascalCase của `_HC_RECORD_TYPES` (`"steps" → "Steps"`, `"heart_rate" → "HeartRate"`, `"sleep_minutes" → "SleepSession"`, `"weight_kg" → "Weight"`, `"blood_pressure_systolic"/"blood_pressure_diastolic" → "BloodPressure"`) `[RT#6]`.
   - Bọc từng lệnh `await _upsert_chunk(db, chunk)` trong `async with db.begin_nested():`. Khi chunk lỗi, duyệt **toàn bộ bản ghi `r` trong `chunk`**, ánh xạ `r.metric_type` sang `failed_hc_types` (nếu gặp `metric_type` chưa có trong bảng ánh xạ thì đặt cờ `freeze_all_tokens = True`).
   - Bọc luôn `await _apply_deletions(db, device, ...)` trong `async with db.begin_nested():` (với `source = _derived_source(device)`); vì `HealthDeletionIn` không mang `record_type`, nếu `_apply_deletions` lỗi thì đặt `freeze_all_tokens = True` để giữ nguyên mọi `next_changes_tokens` `[RT#6]`.
   - Chỉ truyền các mục trong `batch.next_changes_tokens` có `record_type not in failed_hc_types` (và `not freeze_all_tokens`) vào `_upsert_sync_state_success(...)`.
3. **Sửa tự rời nhóm 500 & đuổi khỏi phòng WS (`U12`) `[RT#10]`**:
   - Giữ nguyên chữ ký trả về `ConversationDTO` của `services/chat.py:remove_group_member` (không trả tuple làm vỡ 6 caller trong `test_conversations_group.py:201-651` và schema `ConversationResponse.data: ConversationDTO` không nullable `[RT#10]`): khi `target_id == actor_id`, chạy `await leave_group(db, conversation_id, actor_id)` rồi nạp lại `ConversationDTO` theo khóa chính `conversation_id` (không lọc `deleted_at IS NULL` để hoạt động cả khi thành viên cuối cùng rời nhóm), commit xong trong `conversations.py:1182-1211`, gọi `ws_manager.leave_user_room(str(user_id), f"conv:{conversation_id}")`, và chỉ phát `chat.conversation.updated` nếu còn thành viên trong phòng.
4. **Hoàn thiện `/v1/chat/*` REST (`U13`) `[RT#10]`**:
   - Thêm `await db.commit()` ngay sau `chat_svc.get_conversations(...)` trong `chat_rest.py:list_conversations`.
   - Gắn `dependencies=[Depends(rate_limit_conversation_create)]` cho `POST /v1/chat/conversations`.
   - Bắt `(ValueError, PermissionError)` → `403 CHAT_FORBIDDEN` thống nhất trên reaction/pin/unpin (riêng lỗi không tìm thấy → `404`), và đặt `async with db.begin_nested():` bắt `IntegrityError` **ngay bên trong** `services/chat.py:react_to_message` & `pin_message` (trả lại `_load_message_dto(...)` sạch sẽ sau khi savepoint rollback, tránh `UnboundLocalError` trên `msg` trong `chat_rest.py` `[RT#10]`).
5. **Tương thích `json_object` trên `ai-worker` (`U14`)**:
   - Cập nhật `_EXERCISE_JSON_SCHEMA` trong `llm_proxy_service.py` sang đối tượng gốc `{"suggestions": [...]}` tương thích tuyệt đối với `response_format={"type": "json_object"}`.
   - Trong `generate_exercise_suggestions`, nếu `isinstance(suggestions, dict)` và `isinstance(suggestions.get("suggestions"), list)` thì lấy danh sách bên trong; vẫn giữ tương thích nếu trả `list` trần.
6. **WS `auth_first_frame` Fail-Closed (`U17`) `[RT#10]`**:
   - Trong `server/backend/app/ws/auth_first_frame.py:106-155`: thêm tham số `close_code: int = AUTH_REJECTED_CLOSE_CODE` vào `async def _reject(ws: WebSocket, code: str, message: str, *, close_code: int = AUTH_REJECTED_CLOSE_CODE)` (`[RT#10]`, không gọi trùng keyword `code=1013`), bắt buộc `ws_ticket` phải có `jti` không rỗng, và khi `get_redis()` hoặc `exists()` lỗi/timeout thì gọi `await _reject(ws, "AUTH_UNAVAILABLE", "Authentication service temporarily unavailable.", close_code=1013)` rồi trả `None`.
   - Đồng thời cập nhật fixture mock `get_redis` không chỉ ở `test_ws_single_accept.py` mà cả `test_authz_cross_user_ws.py` và `test_presence_broadcast.py` (khi chạy không có Redis cục bộ) `[RT#10]`.
7. **Chống DNS-Rebinding & sửa Relative Redirect trên `ai-worker` (`U18`) `[RT#10]`**:
   - Dùng `urllib.parse.urljoin(current_url, location)` trên URL mang hostname gốc trước khi kiểm tra lại `_validate_url` cho mỗi bước redirect.
   - Mở bọc `ip = ip.ipv4_mapped or ip` trong `_is_private_ip` (chặn bypass `::ffff:100.64.0.1` khớp `rate_limit.py:30-31`) `[RT#10]`.
   - Ghim IP đã xác thực ở tầng kết nối (`httpcore` custom `NetworkBackend` / `SyncConnectionPool` giữ nguyên `current_url` là hostname để `urljoin`, header `Host`, TLS SNI và xác thực chứng chỉ SAN hoạt động nguyên vẹn, tuyệt đối không tắt `verify=True`), đặt `AI_ALLOWED_IMAGE_HOSTS: ${AI_ALLOWED_IMAGE_HOSTS:-minio:9000}` trong `docker-compose.prod.yml`, và bổ sung test vào `server/services/ai-worker/tests/test_image_loader_security.py` `[RT#10]`. <!-- Updated: Validation Session 1 - apply RT#5, RT#6, RT#10 -->

## File Inventory (--deep)

| File | Action | Rough Size | Test Impact |
|---|---|---|---|
| `server/backend/app/core/security.py` | Modify | ~30 LoC | Thêm test `create_restore_ticket` & `get_current_user_for_restore` |
| `server/backend/app/api/v1/endpoints/auth.py` | Modify | ~85 LoC | Thêm test restore ticket, soft-delete block, Redis OTP attempt cap |
| `server/backend/app/api/v1/endpoints/users.py` | Modify | ~25 LoC | Cập nhật test `POST /v1/users/me/restore` & `compare_digest` |
| `server/backend/app/services/refresh_tokens.py` | Modify | ~15 LoC | Thêm test chặn rotate trên tài khoản đã xóa mềm / `tokens_invalidated_at` |
| `server/backend/app/services/health_sync.py` | Modify | ~35 LoC | Thêm test savepoint chunk failure, không đẩy `changes_token`, xóa `google_health` |
| `server/backend/app/services/chat.py` | Modify | ~25 LoC | Test `remove_group_member` khi `target_id == actor_id` + double-tap reaction |
| `server/backend/app/api/v1/endpoints/conversations.py` | Modify | ~20 LoC | Test HTTP 200 tự rời nhóm + `ws_manager.leave_user_room` được gọi |
| `server/backend/app/api/v1/chat_rest.py` | Modify | ~35 LoC | Test commit AI conversation lần đầu, rate limit create, 403 pin/reaction |
| `server/backend/app/ws/auth_first_frame.py` | Modify | ~15 LoC | Test fail-closed 1013 khi Redis lỗi/timeout |
| `server/services/ai-worker/app/services/llm_proxy_service.py` | Modify | ~25 LoC | Cập nhật `test_llm_proxy_service.py` với phản hồi `{"suggestions": [...]}` |
| `server/services/ai-worker/app/services/image_loader.py` & `tests/test_image_loader_security.py` | Modify | ~65 LoC | `urljoin`, `ip.ipv4_mapped`, ghim IP tầng `httpcore` transport `[RT#10]` |
| `server/infra/docker/docker-compose.prod.yml` | Modify | ~3 LoC | Đặt `AI_ALLOWED_IMAGE_HOSTS: ${AI_ALLOWED_IMAGE_HOSTS:-minio:9000}` cho `ai-worker` `[RT#10]` |

## Tasks & Steps

- [x] Hiện thực `create_restore_ticket` (`"typ": "restore_ticket"`) trong `core/security.py`, cập nhật `get_current_user_for_restore` + blacklist `jti` + kiểm tra `purge_at` trong `restore_account`, ép MFA trước `restore_ticket`, sửa `reset-password` không rollback mất mật khẩu, và chặn cả 2 nhánh `rotate_refresh_token` bằng `RefreshTokenError` (`[RT#5]`).
- [x] Thay so sánh OTP bằng `hmac.compare_digest`, thêm bộ đếm Redis (`auth:otp:attempts:{purpose}:{email}`) cho cả `verify-otp` và `soft_delete_account`, và xóa counter trong `request_otp` + khi xác minh thành công (`[RT#5]`).
- [x] Khai báo `METRIC_TYPE_TO_HC_RECORD_TYPE`, bọc cả `_upsert_chunk` lẫn `_apply_deletions` trong `async with db.begin_nested():`, gom mọi `record_type` trong chunk lỗi để lọc `next_changes_tokens`, và truyền `_derived_source(device)` vào `_apply_deletions` (`[RT#6]`).
- [x] Sửa `remove_group_member` (`chat.py` & `conversations.py`) giữ trả về `ConversationDTO` nạp lại theo khóa chính (khớp 6 caller `test_conversations_group.py` & `ConversationResponse`) và luôn gọi `ws_manager.leave_user_room` (`[RT#10]`).
- [x] Bổ sung `await db.commit()`, `rate_limit_conversation_create`, xử lý `PermissionError → 403` cho `chat_rest.py`, và đặt `begin_nested()` bắt `IntegrityError` bên trong `services/chat.py:react_to_message` & `pin_message` (`[RT#10]`).
- [x] Cập nhật `llm_proxy_service.py` (`{"suggestions": [...]}`) và `image_loader.py` (`urljoin`, `ip.ipv4_mapped`, ghim IP tầng `httpcore` transport, `${AI_ALLOWED_IMAGE_HOSTS:-minio:9000}` trong compose) + mở rộng `test_image_loader_security.py` (`[RT#10]`).
- [x] Thêm `close_code: int = AUTH_REJECTED_CLOSE_CODE` vào `_reject` và yêu cầu `jti` không rỗng trong `ws/auth_first_frame.py` (fail-closed `1013 AUTH_UNAVAILABLE`), mock `get_redis` trong các file WS test, và viết unit tests cho toàn bộ 7 phát hiện (`[RT#10]`).

## Test Scenario Matrix (--deep)

| Priority | Scenario | Input / Trigger | Expected Outcome | Owning Test Suite |
|---|---|---|---|---|
| Critical | Chu trình xóa mềm → khôi phục 30 ngày & chặn bypass `[RT#5]` | Xóa mềm tài khoản (có/không MFA) → thử `login`, `login/mfa`, `verify-otp (login)`, `reset-password`, `refresh` (grace & chuẩn) → dùng `restore_ticket` (`typ="restore_ticket"`) gọi `/v1/users/me/restore` 2 lần | Các luồng auth trả `403 ACCOUNT_PENDING_DELETION` (MFA yêu cầu TOTP trước khi phát `restore_ticket`, `reset-password` không rollback mất mật khẩu); lần 1 `restore_ticket` khôi phục thành công, lần 2 bị từ chối vì `jti` đã blacklist; access token cũ bị chặn | `server/backend/tests/api/test_account_restore_lifecycle.py` |
| Critical | Brute-force OTP khi bảng `EmailOtp` lỗi ghi | Mock DB audit fail, gửi sai OTP `OTP_MAX_ATTEMPTS` lần | Lần vượt ngưỡng xóa key OTP Redis và trả `429`/`400 OTP_MAX_ATTEMPTS` | `server/backend/tests/api/test_otp_security.py` |
| High | Health Connect chunk lỗi giữa batch | Batch 2 chunk, chunk 1 thành công, chunk 2 lỗi DB | Transaction không vỡ 500, trả `status="partial"`, `next_changes_tokens` của loại bị lỗi KHÔNG bị đẩy tiến | `server/backend/tests/services/test_health_sync_savepoint.py` |
| High | Tự rời nhóm chat qua `DELETE /members/{self}` | Thành viên gọi `DELETE /v1/conversations/{id}/members/{self_id}` | Trả `200`, commit xóa thành viên và `ws_manager.leave_user_room` được gọi đúng 1 lần | `server/backend/tests/api/test_group_self_remove.py` |
| High | WebSocket `ws_ticket` khi Redis sập | Mock `get_redis()` raise `ConnectionError` / `TimeoutError` | Handshake bị từ chối fail-closed (`1013` / `AUTH_UNAVAILABLE`), không mở phiên | `server/backend/tests/ws/test_ws_single_accept.py` |
| Medium | AI exercise suggestions với `json_object` | Mock proxy tuân thủ OpenAI trả `{"suggestions": [{...}]}` | Trả đúng danh sách gợi ý từ LLM, không rơi sang fallback quy tắc | `server/services/ai-worker/tests/test_llm_proxy_service.py` |
| Medium | AI image loader redirect tương đối, `ipv4_mapped` & DNS rebinding `[RT#10]` | `302 Location: /meals/a.jpg`, `::ffff:100.64.0.1`, và DNS đổi sang `127.0.0.1` | Redirect tương đối nối đúng URL; `ipv4_mapped` CGNAT & DNS rebinding bị chặn ở tầng transport | `server/services/ai-worker/tests/test_image_loader_security.py` |

## Dependency Map (--deep)

- **Upstream**: Phase 1 (chia sẻ `conversations.py` — cần chạy sau hoặc ghép sạch diff trên `conversations.py`).
- **Downstream**: Phase 7 cập nhật `test_ws_single_accept.py` theo hành vi fail-closed của `U17` và cập nhật ghi chú tài liệu `C4`.

## Verification

- `pytest server/backend/tests/api/test_account_restore_lifecycle.py server/backend/tests/api/test_otp_security.py server/backend/tests/services/test_health_sync_savepoint.py server/backend/tests/test_conversations_group.py server/backend/tests/api/test_group_self_remove.py` → 100% xanh.
- `pytest server/services/ai-worker/tests/` → 100% xanh.
- `pytest server/backend/tests/contracts/test_openapi_no_drift.py` → 100% xanh.

## Risk & Rollback

- **Rủi ro**: Chuyển `ws/auth_first_frame.py` sang fail-closed có thể làm các bài test WS cũ không mock Redis bị fail ngay lập tức.
- **Giảm thiểu**: Phối hợp mock `get_redis` ngay trong test fixture của `test_ws_single_accept.py` (đồng thời hoàn thiện triệt để ở Phase 7 `U24`).
- **Rollback**: Tách commit rõ giữa `server/backend` và `server/services/ai-worker` để có thể hoàn tác từng phần nếu cần.
