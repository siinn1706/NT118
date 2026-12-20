---
title: "HealthOS Post-Ultra Review Remediation (28 Ultra Findings + 4 Pixel 8 Polish Items)"
description: "Khắc phục trọn bộ 28 phát hiện xác thực từ lượt review codebase --ultra (U1..U28) và 4 mục tinh chỉnh máy thật Pixel 8 (C1..C4) xuyên suốt Backend, Web BFF, AI Worker, Infra và Android"
status: in-progress
priority: P1
effort: "~5-7d"
branch: feat/healthos-hardening-and-mobile-upgrades
tags: [android, backend, frontend, security, pdf, ppg, ocr, safety, nfc, coach, infra, tests]
blockedBy: []
blocks: []
created: 2026-12-20
---

# HealthOS Post-Ultra Review Remediation

## Overview

Kế hoạch `--deep` này đóng toàn bộ **28 phát hiện đã xác thực (`U1..U28`)** từ đợt review toàn bộ codebase `/ak-code-review codebase --ultra` ngày 20/12/2026 ([261220-0105-code-review-codebase-ultra.md](../reports/261220-0105-code-review-codebase-ultra.md), biên lai `ultra: union=28/59 single_candidate_only=15`) cùng **4 mục tinh chỉnh trên máy thật Pixel 8 (`C1..C4`)** đã đối chiếu trực tiếp trên mã nguồn. Không chạm vào 21 file icon/theme đang chờ trong working tree; giữ nguyên mọi quyết định sản phẩm đã chốt của chủ đề án.

## Quyết định khuyến nghị đã chốt (Ủy quyền tự động 2026-12-20)

1. **Mục Thuốc & bảo vệ PHI trong PDF online Android (`U1`, `[RT#1]`)**: Gửi `includeSensitive = true` từ `HealthReportPdfExporter.kt` cho thao tác xuất báo cáo khám bệnh 1 chạm có chủ ý để bản WeasyPrint khớp hoàn toàn về dữ liệu lâm sàng với `LocalClinicalPdfRenderer`; đồng thời khóa khối `EmergencyProfile` + `MedicationPlan` trong `clinical_header` sau `params.include_sensitive` (bảo toàn tùy chọn ẩn dữ liệu nhạy cảm trên Web) và truyền `url_fetcher` từ chối mọi giao thức mạng/tệp cục bộ vào WeasyPrint.
2. **Hợp đồng khôi phục tài khoản 30 ngày (`U7`, `[RT#5]`)**: Khi tài khoản đã xóa mềm (`deleted_at != None`, trong hạn 30 ngày `purge_at > now`) đăng nhập qua password/OAuth/OTP, nếu bật MFA phải vượt qua TOTP trước rồi mới trả `403 ACCOUNT_PENDING_DELETION` kèm `restore_ticket` JWT thời hạn 15 phút (`"typ": "restore_ticket"`, dùng một lần và blacklist `jti` sau khi khôi phục thành công tại `POST /v1/users/me/restore`); khóa đồng bộ việc phát phiên đầy đủ ở `verify-otp (login)`, `login/mfa`, `reset-password` (không rollback mất mật khẩu sau `GETDEL`) và cả hai nhánh (grace + chuẩn) của `rotate_refresh_token` bằng `RefreshTokenError`.
3. **UX SOS `DISPATCHING` & tách tác vụ `singleTask` (`U5`, `[RT#11]`)**: Cho phép bấm Back / *"Thu nhỏ về ứng dụng"* trên `SosCountdownActivity` ở pha `DISPATCHING` (mở `MainActivity` + `finish()`, không hủy `SosAlertService`); giữ `ActiveSosDispatchBanner` trong `Column` khi `LockGate.Open` (không đè thanh tiêu đề), chỉ hiển thị banner trạng thái chỉ đọc không lộ PHI trên `AppLockOverlay` khi `LockGate.Locked`; đặt `android:taskAffinity=""` + `android:excludeFromRecents="true"` cho `SosCountdownActivity` và `EmergencyCardActivity` kèm `EmergencyCardActivity.openIntent(context)` (`FLAG_ACTIVITY_NEW_TASK`) trên cả 4 caller.
4. **Thích ứng Camera PPG cho thanh camera ngang Pixel 8 (`U4`, `[RT#8]`)**: Kết hợp cổng nhận diện sắc độ BT.601 3 nhánh (`1a` ánh sáng thường chặn bàn gỗ ấm, `1b` visor Pixel 8 đỏ mờ, `2` bão hòa flash `-G` tối đa `Y=242`) + trễ chống nhiễu `≤ 9` khung & `≤ 350 ms` chỉ bật khi `samples.isNotEmpty()` với `maxFrameGapMs = 750L` + gộp khóa `CONTROL_AF_MODE_OFF`/`CONTROL_EXTENDED_SCENE_MODE_DISABLED` vào cùng `Camera2CameraControl.setCaptureRequestOptions` với `AE_LOCK`/`AWB_LOCK` + đồng hồ neo theo `measurementStartMs` (reset khi `NO_FINGER`) + khung `PreviewView` tròn gọn trong vòng đo.
5. **Hạ tầng Tunnel, `ai-worker`, `ws_smoke_ticket` & `queue-worker` (`U8`, `U9`, `U10`, `U20`, `U28`, `[RT#3, RT#4, RT#9]`)**: Bật `TRUST_PROXY: "1"` trên `frontend`, thêm `APP_URL` vào `TARGETS["compose-prod"]` và bắt buộc `APP_URL` HTTPS ở production cho cả 4 dịch vụ backend (`migrate`, `core-be`, `queue-worker`, `queue-beat`), thêm `extra_hosts: ["host.docker.internal:host-gateway"]` + `${AI_ALLOWED_IMAGE_HOSTS:-minio:9000}` cho `ai-worker`, giới hạn kiểm tra `EXPO_PUBLIC_*` & `assertMobileOAuthRedirectAllowlist` vào `--target mobile`, đổi `ANDROID_APP_LINK_PACKAGE_NAME` mặc định sang `vn.uit.healthos`, dùng `WS_SMOKE_USER_ID` cô lập (tuyệt đối không dùng AI bot) kèm secret `>= 32` ký tự, và gỡ đồng bộ stub chết `services/queue-worker` khỏi `render-env.mjs` cùng toàn bộ script/compose consumer.

## Ma trận truy vết phát hiện → Phase

| Phase | Phát hiện đảm nhiệm | Trọng tâm |
|---:|---|---|
| 1 | `U1`, `U3`, `U19` | PDF WeasyPrint đồng nhất với PDF offline & proxy stream `/file` cho Web BFF / ảnh chat |
| 2 | `U8`, `U9`, `U10`, `U20`, `U28` | Hạ tầng Tunnel prod, `TRUST_PROXY=1`, `APP_URL`/NFC URL, `ws_smoke_ticket`, `bff-api.yaml` |
| 3 | `U7`, `U11`, `U12`, `U13`, `U14`, `U17`, `U18` | Bảo mật Auth/Restore/OTP, Health Sync savepoint, Chat self-remove/commit, AI Worker JSON/SSRF, WS fail-closed |
| 4 | `U2`, `U5`, `U22`, `U26`, `C4` | Dual-SIM SOS SMS, UX SOS `DISPATCHING` & tách task, NFC non-NDEF/khóa ghi, dọn phiên/boot receiver |
| 5 | `U4` | Thích ứng Camera PPG cho Pixel 8 visor & đèn flash mạnh (BT.601, AF/macro, hysteresis, preview tròn) |
| 6 | `U6`, `U25` | Bộ phân tích OCR nhãn thuốc (`MedLabelParser`), dạng `drops` (`Nhỏ mắt`) & khóa vuốt `MedLabelScanSheet` |
| 7 | `U15`, `U16`, `U21`, `U23`, `U24`, `U27`, `C1`, `C2`, `C3`, `C4` | Smart Coach, đồng bộ Home, Share/Shortcut/Haptics, test đa nền tảng Windows/offline & hợp đồng Retrofit |

## Phases

| # | Phase | Status |
|---:|---|---|
| 1 | [Server Clinical PDF Parity & Web BFF Streaming Proxies](./phase-01-clinical-pdf-parity-and-bff-streams.md) | Implemented |
| 2 | [Production Tunnel, BFF Rate-Limit, Env & Emergency URL Guardrails](./phase-02-prod-tunnel-bff-env-and-url-guardrails.md) | Implemented |
| 3 | [Backend Auth/Restore, Health Sync, Chat & AI Worker Hardening](./phase-03-backend-auth-healthsync-chat-and-ai-hardening.md) | Implemented |
| 4 | [Android Safety Net: Dual-SIM SOS SMS, Active SOS UX & NFC Resilience](./phase-04-android-safety-dualsim-sos-and-nfc-resilience.md) | Implemented — device check pending |
| 5 | [Camera PPG Real-Device Adaptation for Pixel 8 Visor & Bright Torch](./phase-05-camera-ppg-pixel8-visor-and-torch-adaptation.md) | Implemented — Pixel 8 check pending |
| 6 | [Offline Medication OCR Parser, Drops Form & Scan Sheet Guards](./phase-06-offline-med-ocr-parser-and-drops-support.md) | Implemented |
| 7 | [Smart Coach, Home Sync, OS Polish & Cross-Platform Test Hygiene](./phase-07-coach-home-os-polish-and-cross-platform-tests.md) | Implemented |

## Dependencies

Thứ tự đề xuất: **1 → 2 → 3 → 4 → 5 → 6 → 7** (trong đó nhóm Backend/Infra `1–3` và nhóm Android `4–6` có thể thực hiện tuần tự rõ ràng; Phase 7 tổng hợp kiểm thử hợp đồng Retrofit/WS/Windows và đối soát tài liệu ở cuối).

- Phase 2 phụ thuộc Phase 1 để đồng bộ danh sách route BFF `/file` mới vào `server/contracts/openapi/bff-api.yaml` (`U28`) và `core-api.yaml`.
- Phase 4 phụ thuộc Phase 2 ở chính sách URL khẩn cấp thống nhất giữa `APP_URL` backend (`U10`) và `NfcPayloadPolicy` trên Android (`U10`, `U22`).
- Phase 7 phụ thuộc Phase 1–3 (`core-api.yaml` mới nhất cho `test_mobile_route_mapping.py`, WS fail-closed `U17` cho `test_ws_single_accept.py`) và Phase 4–6 (`C4` tài liệu kiểm chứng Pixel 8 & NFC).

## Extension Trace (Ranh giới Streaming `/file` dùng chung)

Phase 1 thống nhất mẫu proxy tải nhị phân có xác thực trên ranh giới Core API ↔ Next.js BFF qua 5 biến thể đã được kiểm chứng thực tế: (1) Báo cáo PDF (`/v1/reports/export-pdf/{id}/file`), (2) Xuất dữ liệu GDPR dạng `.tar.gz` (`application/gzip`, `/v1/users/me/export/{id}/file`), (3) Tệp lịch hẹn (`appointment_assets.py`, `/v1/appointments/{id}/assets/{asset_id}/file`), (4) Tệp đơn thuốc (`prescriptions.py`, `/v1/appointments/{id}/prescription/assets/{asset_id}/file`), và (5) Tệp đính kèm chat (`conversations.py`, `/v1/conversations/{id}/attachments/...`). Hợp đồng giữ ổn định: Core luôn đọc qua `asyncio.to_thread(read_object_with_meta, ...)`, ánh xạ `FileNotFoundError → 404` và `RuntimeError → 503 STORAGE_UNAVAILABLE`, kẹp MIME theo danh sách cho phép (`CHAT_IMAGE_ALLOWED_MIME_TYPES` = `jpeg/png/webp` cho chat), gắn `X-Content-Type-Options: nosniff` + `Content-Disposition`; BFF thêm `"x-content-type-options"` vào `BINARY_SAFE_RESPONSE_HEADERS`, luôn chuyển tiếp qua `coreFetchStream(..., { binary: true })`, và không bao giờ trả URL `http://minio:9000` về trình duyệt. Nếu thêm biến thể tài liệu thứ 6 sau này (ví dụ xuất biên bản khám), chỉ cần thêm một route kiểm tra quyền sở hữu và gọi lại cùng helper `read_object_with_meta` + `coreFetchStream`, không cần thêm lớp framework trừu tượng mới.

## Success Criteria

- [ ] PDF WeasyPrint online khớp dữ liệu lâm sàng với `LocalClinicalPdfRenderer` (đủ thông tin bệnh nhân/khẩn cấp/thuốc/nước khi `include_sensitive=true`, ẩn sạch PHI nhạy cảm khi `include_sensitive=false`, sandbox WeasyPrint `url_fetcher`, không còn mã viết hoa thô hay `0 bpm`, tuân thủ thuốc tính đúng theo `ReminderOccurrence`, không gọi LLM thừa trong worker PDF).
- [ ] Cả 4 luồng tải file Web BFF (PDF, GDPR `.tar.gz`, tệp lịch hẹn, tệp đơn thuốc) hoạt động qua Cloudflare Tunnel với `X-Content-Type-Options: nosniff` xuyên tầng mà không phát URL `http://minio:9000`; `get_chat_attachment` kẹp MIME `jpeg/png/webp` + `nosniff` + `FileNotFoundError → 404` + `RuntimeError → 503`.
- [ ] `TRUST_PROXY=1` và `APP_URL` HTTPS được cưỡng chế trong production (gồm cả `TARGETS["compose-prod"]` và 4 dịch vụ backend); `render-env.mjs --target prod` chạy xanh khớp `docs/backend-tunnel.md`; BFF HIBP chuyển tiếp `visitorIpHeaders` + `429`; `ws_smoke_ticket` dùng `WS_SMOKE_USER_ID` cô lập với `hmac.compare_digest` và secret `>= 32` ký tự.
- [ ] Khôi phục tài khoản 30 ngày hoạt động nhất quán với `"typ": "restore_ticket"` (MFA trước khi cấp, dùng một lần blacklist `jti`, `RefreshTokenError` ở cả 2 nhánh rotate), OTP có bộ đếm Redis reset sạch ở `request_otp` + `hmac.compare_digest`, `health_sync` bọc savepoint cả `_upsert_chunk` lẫn `_apply_deletions` với bảng ánh xạ `METRIC_TYPE_TO_HC_RECORD_TYPE`, tự rời nhóm trả `ConversationDTO` 200 + `leave_user_room`, `chat_rest` commit hội thoại AI và savepoint reaction/pin bên trong service, `ai-worker` parse được `json_object` và chặn DNS-rebinding/`ipv4_mapped`/redirect tương đối ở tầng `httpcore` transport, WS `auth_first_frame` fail-closed `1013`.
- [ ] SOS SMS chạy ổn định trên máy Dual-SIM / eSIM chỉ dữ liệu (tương thích `minSdk=29` + failover bất đồng bộ 1 lần từ `SosEventReceiver`); SOS `DISPATCHING` cho phép thu nhỏ về `MainActivity` không khóa Back, banner giữ trong `Column` lúc mở khóa và chỉ đọc không lộ PHI lúc khóa, `EmergencyCardActivity.openIntent` gắn `FLAG_ACTIVITY_NEW_TASK` cùng `taskAffinity=""`; NFC phân biệt `TagLostException` trước `IOException`, chỉ reset `writingGuard` khi `!succeeded` và khóa đóng dialog khi `Writing`.
- [ ] Camera PPG đo được nhịp tim thực trên thanh camera ngang Pixel 8 lẫn đèn flash sáng (không false positive bàn gỗ ấm/trắng chói, không kẹt vùng chết YUV, AF/macro lock gắn vào `Camera2CameraControl`, hysteresis `≤ 9` khung & `≤ 350 ms` với `maxFrameGapMs=750L`, có preview tròn căn ống kính, không timeout sớm trước khi đặt tay).
- [ ] `MedLabelParser` xử lý đúng khoảng giờ (`trước ăn 2h`, `cách 8h`, `every 8 hours`), dạng `drops` (`Nhỏ mắt`), dòng đơn thuốc gộp, tiêu đề hành chính; `MedLabelScanSheet` dùng đúng `rememberBottomSheetState` + `rememberUpdatedState(busy)` khóa vuốt/Back khi đang xử lý.
- [ ] Toàn bộ kiểm thử xanh 100% trên Windows & offline: `.\gradlew.bat assembleDebug testDebugUnitTest lintDebug :app:assembleBenchmark :app:assembleNonMinifiedRelease`, `pytest` (`server/backend`, `ai-worker`, `notification`), `node --test server/infra/scripts/render-env.test.mjs`, `vitest` (`assetlinks.json`), và `test_mobile_route_mapping.py` (dùng `parents[4]`) kiểm tra thật toàn bộ Retrofit Kotlin API + OkHttp SSE (`> 0` route).

## Red Team Review

### Session — 2026-12-20
**Report**: [261220-0120-red-team-post-ultra-review-remediation.md](../reports/261220-0120-red-team-post-ultra-review-remediation.md)
**Findings**: 15 total (15 accepted, 0 rejected) — 8 Critical, 6 High, 1 Medium (4-persona adversarial pass: Security Adversary / Fact Checker, Failure Mode Analyst / Flow Tracer, Assumption Destroyer / Scope Auditor, Scope & Complexity Critic / Contract Verifier).

| ID | Persona | Severity | Target | Decision | Summary |
|---|---|---|---|---|---|
| `[RT#1]` | Security Adversary | Critical | Phase 1 | Accepted | Khóa `EmergencyProfile`/`MedicationPlan` trong `clinical_header` sau `params.include_sensitive` và truyền deny-all `url_fetcher` vào WeasyPrint |
| `[RT#2]` | Failure Mode + Contract | Critical | Phase 1 | Accepted | Sửa chữ ký `read_object_with_meta` (`FileNotFoundError`/`RuntimeError`), thêm `x-content-type-options` vào `BINARY_SAFE_RESPONSE_HEADERS`, sửa `.tar.gz`/`application/gzip`, router `appointment_assets.py`/`prescriptions.py`, giữ `jpeg/png/webp`, sửa 3 mock + `LocalClinicalPdfModelTest.kt:288` |
| `[RT#3]` | Failure Mode + Assumption | Critical | Phase 2 | Accepted | Thêm `APP_URL` vào `TARGETS["compose-prod"]` và cả 4 service backend, dùng `runtime_env in PROTECTED_RUNTIME_ENVS`, gate `assertMobileOAuthRedirectAllowlist` trên `mobile`, cập nhật toàn bộ consumer `queue-worker` và 3 bộ test liên quan |
| `[RT#4]` | Security Adversary | Critical | Phase 2 | Accepted | Cấm dùng `ai-bot` làm `ws_smoke_ticket` (tránh lộ hội thoại AI chéo user); dùng `WS_SMOKE_USER_ID` cô lập, secret `>= 32` ký tự, wire `WS_SMOKE_SECRET`, sửa `ws-corebe-smoke.py` (`client:hello` & `4003`) |
| `[RT#5]` | Security + Failure Mode | Critical | Phase 3 | Accepted | Dùng claim `"typ": "restore_ticket"` (không phải `"type"`), ép MFA trước `restore_ticket`, kiểm tra `purge_at` + blacklist `jti`, tránh rollback mất mật khẩu ở `reset-password`, dùng `RefreshTokenError` ở cả 2 nhánh rotate, xóa `auth:otp:attempts` ở `request_otp` + áp dụng cho `soft_delete_account` |
| `[RT#6]` | Failure Mode Analyst | Critical | Phase 3 | Accepted | Khai báo bảng `METRIC_TYPE_TO_HC_RECORD_TYPE` cho chunk trộn nhiều loại metric và bọc `_apply_deletions` trong `begin_nested()` |
| `[RT#7]` | Failure Mode + Scope | Critical | Phase 4 | Accepted | Guard `activeModemCount` theo `API 30+` (`minSdk=29`), dùng API 34+ `getSubscriptionId` không cần quyền (`runCatching` API 29–33), nối failover bất đồng bộ 1 lần SIM 2 trên `SosEventReceiver`/`SosController` |
| `[RT#8]` | Failure Mode + Contract | Critical | Phase 5 | Accepted | Siết ngưỡng BT.601 1a/1b/2 chống bàn gỗ ấm & trắng chói, bật hysteresis chỉ khi `samples.isNotEmpty()` (`<= 9` khung & `<= 350 ms`, `maxFrameGapMs=750L`), reset `measurementStartMs`, gộp AF/macro vào `Camera2CameraControl`, cập nhật 3 fixture `PpgSignalProcessorTest.kt` |
| `[RT#9]` | Security Adversary | High | Phase 2 | Accepted | Forward `visitorIpHeaders` + `429` trên BFF HIBP, tạo `rate_limit_pwned_check` trong `rate_limit.py`, siết `NfcPayloadPolicy` (`rawUserInfo`, single-label, IPv6/CGNAT, `/e/`) |
| `[RT#10]` | Security + Contract | High | Phase 3 | Accepted | Thêm `close_code` kwarg vào `_reject` + yêu cầu `jti` + mock Redis cho mọi WS test; giữ `remove_group_member` trả `ConversationDTO`; đặt `begin_nested()` bên trong `services/chat.py`; ghim IP tầng `httpcore` transport + `ipv4_mapped` + `${AI_ALLOWED_IMAGE_HOSTS:-minio:9000}` |
| `[RT#11]` | Security + Failure Mode | High | Phase 4 | Accepted | Giữ `ActiveSosDispatchBanner` trong `Column` lúc mở khóa & chỉ đọc không lộ PHI lúc khóa; `EmergencyCardActivity.openIntent` gắn `FLAG_ACTIVITY_NEW_TASK` ở cả 4 caller; `SosCountdownActivity` thu nhỏ mở `MainActivity` + `finish()`; `SosController.onSessionEnded()` kiểm tra `event.isActive` |
| `[RT#12]` | Failure Mode Analyst | High | Phase 4 | Accepted | Chỉ reset `writingGuard.set(false)` trong `finally` khi `!succeeded` và rethrow `TagLostException` trước `IOException` trong `formatBlankTag` |
| `[RT#13]` | Contract Verifier | High | Phase 6 | Accepted | Giữ API `rememberBottomSheetState` (Compose BOM `2026.11.01`), dời `busy` + `rememberUpdatedState(busy)` lên trước `sheetState` kèm `sheetGesturesEnabled = !busy` và `shouldDismissOnBackPress = !busy` |
| `[RT#14]` | Failure Mode + Contract | High | Phase 7 | Accepted | Giữ `stripShareExtras` trong `IncomingSharedImage.ingestFromIntent` chỉ khi hoàn tất (không trên `CancellationException`), đặt `HomeRepository` stale `summaryJson = null` (không `"{}"`), dùng `parents[4]` trong `test_mobile_route_mapping.py` (trừ `ClimateApi.kt`, gồm OkHttp SSE `ChatRepository.kt:75`) |
| `[RT#15]` | Assumption Destroyer | Medium | Phase 7 | Accepted | Dùng `VibrationAttributes.USAGE_MEDIA` (hoặc `USAGE_ACCESSIBILITY`) thay vì `USAGE_HARDWARE_FEEDBACK` trong `BreathingHaptics.kt` |

## Validation Log

### Verification Results
- **Tier**: Full (4-persona verification: Fact-Checker, Flow-Tracer, Scope-Auditor, Contract-Verifier)
- **Claims checked**: 25 | **Verified**: 25 | **Failed**: 0 | **Unverified**: 0 *(15 điểm sai lệch phát hiện trong lượt đối soát nguồn thực tế đã được vá trực tiếp vào `plan.md` và `phase-01..07` qua `[RT#1]..[RT#15]`, còn 0 lỗi tồn đọng)*

### Session 1 — 2026-12-20
**Mode**: Autonomous pre-authorized recommended decisions (*"review xong thì lên plan tất cả bằng /ak-plan --deep nhé; vì tôi sẽ đi ngủ, nên cứ làm theo tất cả những gì bạn rcm nhé"*).

| # | Decision Topic | Confirmed Decision | Rationale |
|---|---|---|---|
| 1 | PDF online Android `includeSensitive` & Web PHI gate | Android `HealthReportPdfExporter.kt` gửi `includeSensitive = true`; backend khóa `EmergencyProfile`/`MedicationPlan` trong `clinical_header` sau `params.include_sensitive` + deny-all WeasyPrint `url_fetcher` | Khớp lâm sàng 100% với PDF offline trên Android mà không phá vỡ lựa chọn ẩn dữ liệu nhạy cảm trên Web và chặn SSRF/LFI |
| 2 | Chu trình khôi phục tài khoản 30 ngày (`U7`) | JWT `"typ": "restore_ticket"` (15 phút, dùng 1 lần, blacklist `jti`, cấp sau MFA) + `RefreshTokenError` cho cả 2 nhánh rotate; tách client restore UI sang đợt sau | Đóng kín bypass soft-delete và MFA trên toàn bộ Core API mà không phá vỡ hợp đồng BFF/Android hiện tại |
| 3 | UX SOS `DISPATCHING` & tách tác vụ `singleTask` | Cho phép Back/Thu nhỏ về `MainActivity` trong pha `DISPATCHING`; giữ `Column` banner khi mở khóa & banner chỉ đọc không PHI khi App Lock khóa; `taskAffinity=""` + `EmergencyCardActivity.openIntent` (`FLAG_ACTIVITY_NEW_TASK`) | Loại bỏ bẫy kẹt 20–45s và xung đột `singleTask` mà không làm lộ PHI/cho người lạ hủy SOS qua màn hình khóa |
| 4 | Thích ứng Camera PPG Pixel 8 & đèn flash mạnh | Cổng BT.601 3 nhánh (`1a`/`1b`/`2`), hysteresis `≤ 9` khung & `≤ 350 ms` (`maxFrameGapMs=750L`), AF/macro lock gộp trong `Camera2CameraControl`, preview tròn & `measurementStartMs` | Khắc phục vùng chết đại số YUV trên Pixel 8 visor & flash sáng nhưng vẫn từ chối bàn gỗ ấm, túi tối và ánh sáng trắng chói |
| 5 | Hạ tầng Tunnel prod, `ws_smoke_ticket` & `queue-worker` | Cưỡng chế `TRUST_PROXY=1` và `APP_URL` HTTPS trên cả 4 service backend + `compose-prod`; `WS_SMOKE_USER_ID` cô lập; gỡ `queue-worker` đồng bộ trên toàn bộ script/compose | Loại bỏ fail-open rate limit, rò hội thoại AI bot qua smoke ticket, và lỗi preflight khi chạy tunnel production |

### Whole-Plan Consistency Sweep
- **Files checked**: 8 (`plan.md`, `phase-01`..`phase-07`)
- **Reconciled stale references**:
  - `plan.md`: cập nhật Quyết định #1–#5, Extension Trace và Success Criteria đồng bộ toàn bộ `[RT#1]..[RT#15]` (thay `type="restore_ticket"`, bổ sung `include_sensitive` gate, `WS_SMOKE_USER_ID`, `Column`/read-only SOS banner, `maxFrameGapMs=750L`, `USAGE_MEDIA`, `parents[4]`).
  - `phase-02`: đồng bộ Test Scenario Matrix `ws_smoke_ticket` theo `WS_SMOKE_USER_ID` cô lập, secret `>= 32` ký tự, `client:hello` và `4003`.
  - `phase-03`: cập nhật Pre-Execution Scout Pass (`test_image_loader_security.py`) và Test Scenario Matrix `U7` (MFA trước `restore_ticket`, `jti` dùng một lần, `reset-password` không rollback).
  - `phase-04`: đồng bộ Test Scenario Matrix `U5` (banner chỉ đọc không lộ PHI lúc khóa, `Column` lúc mở khóa), `U22` (`TagLostException → TagLost`, `writingGuard` chỉ reset khi `!succeeded`) và `U26` (`event.isActive` guard).
  - `phase-05`: đồng bộ Test Scenario Matrix `U4` (`Y ∈ [218, 242]`, bàn gỗ ấm/trắng chói/túi tối đều `NO_FINGER`, `maxFrameGapMs=750L`, `measurementStartMs = null`).
  - `phase-07`: đồng bộ File Inventory (`ShareTargetActivity.kt` vs `IncomingSharedImage.kt`, `USAGE_MEDIA`) và Test Scenario Matrix (`test_mobile_route_mapping.py` với `parents[4]`, trừ `ClimateApi.kt`, bao gồm OkHttp SSE `ChatRepository.kt:75`).
- **Unresolved contradictions**: 0

<!-- slug: post-ultra-review-remediation -->
