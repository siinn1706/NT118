# Red Team Review — Post-Ultra Review Remediation Plan (`261219-1806`)

- **Ngày thực hiện**: 2026-12-20
- **Kế hoạch rà soát**: `plans/261219-1806-post-ultra-review-remediation/` (`plan.md` + `phase-01`..`phase-07`)
- **Đội hình Red-Team (7 phases → Full Tier, 4 persona song song chỉ đọc)**:
  1. **Security Adversary** (`Fact Checker`)
  2. **Failure Mode Analyst** (`Flow Tracer`)
  3. **Assumption Destroyer** (`Scope Auditor`)
  4. **Scope & Complexity Critic** (`Contract Verifier`)
- **Tổng hợp kết quả**: Thu được 39 phát hiện thô có đủ `file:line` (`0` phát hiện bị lọc do thiếu bằng chứng mã nguồn), hợp nhất loại trùng và giới hạn trần thành **15 phát hiện (`8 Critical`, `6 High`, `1 Medium`)**. Toàn bộ **15/15 đều được Chấp thuận (`Accept`)** và cập nhật trực tiếp bằng nhãn `[RT#1]`..`[RT#15]` vào kế hoạch theo ủy quyền tự động của chủ đề án.

---

## Bảng tổng hợp 15 phát hiện Red-Team (`[RT#1]`..`[RT#15]`)

| # | Phát hiện | Mức | Persona chính | Quyết định | Áp dụng tại |
|---:|---|---|---|---|---|
| 1 | `clinical_header` vượt cổng `include_sensitive=false` trên Web PDF & WeasyPrint thiếu sandbox `url_fetcher` | Critical | Security, Assumption, Failure | Accept | Phase 1 |
| 2 | Ngược hợp đồng lỗi `read_object_with_meta` (`FileNotFoundError` → 500), `pickBinaryHeaders` cắt `nosniff`, GDPR là `.tar.gz` không phải `.zip`, sai MIME `image/gif` & đường dẫn router/test | Critical | Security, Contract, Failure, Assumption | Accept | Phase 1, `plan.md` |
| 3 | `APP_URL` thiếu trong `TARGETS["compose-prod"]` & `migrate`/`queue-worker`/`queue-beat`, `self.is_production` không tồn tại, `assertMobileOAuthRedirectAllowlist` sập `--target prod`, sót 6 tệp consumer/test | Critical | Assumption, Contract, Security, Failure | Accept | Phase 2 |
| 4 | `ws_smoke_ticket` cấp vé cho `ai-bot` gây rò rỉ xuyên người dùng toàn bộ chat AI, thiếu `WS_SMOKE_SECRET` trong `render-env.mjs`, `ws-corebe-smoke.py` luôn fail trên `/ws` & `/v1/chat/ws/{uuid4}` | Critical | Security, Failure, Assumption | Accept | Phase 2 |
| 5 | `restore_ticket` dùng nhầm claim `"type"` thay vì `"typ"`, cấp trước MFA, chưa revoke `jti`/`purge_at`, `reset_password` rollback mất mật khẩu sau `GETDEL`, `RefreshTokenRevokedError` không tồn tại + nhánh grace 30s, bộ đếm OTP Redis không xóa khi `request-otp` | Critical | Security, Failure, Assumption, Contract | Accept | Phase 3, `plan.md` |
| 6 | `health_sync.py` lọc `next_changes_tokens` bằng `chunk_record_type` không tồn tại & lệch `MetricTypeEnum` vs `_HC_RECORD_TYPES`, `_apply_deletions` ngoài savepoint | Critical | Failure, Contract, Assumption, Security | Accept | Phase 3 |
| 7 | `SmsSender` gọi `activeModemCount` (API 30) & `getSubscriptionIds` (`READ_PHONE_STATE`) dưới `minSdk=29`, và chỉ retry đồng bộ trong khi eSIM chỉ dữ liệu báo lỗi bất đồng bộ về `SosEventReceiver` | Critical | Assumption, Failure | Accept | Phase 4 |
| 8 | Ngưỡng BT.601 PPG nhận nhầm fixture bàn ấm/trắng chói hiện có, hysteresis 10 khung đụng `maxFrameGapMs=500` & cold-start, `measurementStartMs` không reset khi `NO_FINGER`, `Camera2CameraControl` ghi đè `Camera2Interop` | Critical | Failure, Contract, Assumption | Accept | Phase 5 |
| 9 | BFF `check-password-breach` không chuyển tiếp `visitorIpHeaders` (gây DoS toàn web) & `rate_limit_pwned_check` chưa tồn tại; `NfcPayloadPolicy` bỏ sót `rawUserInfo`, IPv6 riêng, CGNAT, single-label & prefix `/e/` | High | Security | Accept | Phase 2 |
| 10 | `_reject(..., code=1013)` gây `TypeError` + 2 file test WS thiếu mock Redis; `remove_group_member` trả tuple làm gãy 6 caller & `ConversationResponse`; `chat_rest` `begin_nested()` gây `UnboundLocalError`; `ai-worker` `image_loader` cần ghim IP tầng transport + `ipv4_mapped` + `test_image_loader_security.py` | High | Contract, Failure, Security, Assumption | Accept | Phase 3 |
| 11 | `ActiveSosDispatchBanner` trong `GlassRoot.foreground` che thanh tiêu đề khi mở khóa & lộ thông tin/hủy SOS khi khóa; `EmergencyCardActivity` thiếu `FLAG_ACTIVITY_NEW_TASK` ở 2 caller; `SafetyCleanupModule` thiếu `Context` DI & không được dừng khi `COUNTDOWN` | High | Security, Failure, Assumption, Contract | Accept | Phase 4, `plan.md` |
| 12 | `finally { writingGuard.set(false) }` mở lại lỗi ghi đúp NFC khi `Success`; `formatBlankTag` bắt `IOException` nuốt mất `TagLostException` | High | Assumption, Failure | Accept | Phase 4 |
| 13 | `MedLabelScanSheet.kt` dùng `rememberBottomSheetState` (BOM `2026.11.01`), khai báo `busy` sau `sheetState` và closure `confirmValueChange` bị đóng băng giá trị `false` cũ | High | Assumption, Failure, Security, Contract | Accept | Phase 6 |
| 14 | `ShareTargetActivity` xóa extras trong `finally` chạy cả khi `CancellationException`; `HomeRepository` `summaryJson="{}"` giải mã thành DTO rỗng non-null; `test_mobile_route_mapping.py` `_REPO_ROOT=parents[3]` trỏ vào `server/` thay vì gốc repo `parents[4]` | High | Failure, Contract, Assumption, Security | Accept | Phase 7 |
| 15 | `BreathingHaptics` dùng `VibrationAttributes.USAGE_HARDWARE_FEEDBACK` vẫn bị tắt theo thiết lập rung chạm (`Touch feedback`) trên Android 13+/Pixel 8 | Medium | Assumption | Accept | Phase 7 |

---

## Chi tiết xét duyệt (`Accept` / `Reject`)

### Finding 1 (`[RT#1]`): `clinical_header` vượt cổng `include_sensitive=false` & WeasyPrint thiếu `url_fetcher` sandbox — CRITICAL
- **Reviewers**: Security Adversary, Assumption Destroyer, Failure Mode Analyst.
- **Bằng chứng**: `server/frontend/src/components/dashboard/reports/ExportPdfDialog.tsx:70-115` (`includeSensitive` mặc định `false`), `server/backend/app/templates/reports/health-report.html.j2:125`, `server/backend/app/tasks/report_pdf.py:47-63`.
- **Disposition**: **Accept** — Bắt buộc khóa phần `EmergencyProfile` (dị ứng, bệnh nền, ICE) và danh sách `MedicationPlan` trong `clinical_header` sau `params.include_sensitive` (và `"medication" in params.sections` cho thuốc), đồng thời truyền deny-all `url_fetcher` cho `weasyprint.HTML(...)` (Phase 1).

### Finding 2 (`[RT#2]`): Hợp đồng `read_object_with_meta`, `pickBinaryHeaders`, `.tar.gz`, MIME & đường dẫn router/test — CRITICAL
- **Reviewers**: Security Adversary, Contract Verifier, Failure Mode Analyst, Assumption Destroyer.
- **Bằng chứng**: `server/backend/app/adapters/storage.py:186-214` (ném `FileNotFoundError` / `RuntimeError`, không bao giờ trả `None`), `server/frontend/src/lib/core-api-proxy.ts:498-516` (`BINARY_SAFE_RESPONSE_HEADERS` thiếu `"x-content-type-options"`), `server/backend/app/services/data_export.py:106` (`.tar.gz`, `application/gzip`), `conversations.py:94` (`jpeg/png/webp`, không có `gif`), `endpoints/appointment_assets.py:213`, `endpoints/prescriptions.py:161`, `tests/api/v1/test_conversations_upload_image.py:178,211,252`, `LocalClinicalPdfModelTest.kt:288`.
- **Disposition**: **Accept** — Cập nhật toàn bộ hợp đồng lỗi, thêm `"x-content-type-options"` vào `BINARY_SAFE_RESPONSE_HEADERS`, sửa extension `.tar.gz`, loại `image/gif`, và sửa đúng danh sách file/test trong Phase 1 và `plan.md`.

### Finding 3 (`[RT#3]`): Lỗi khởi động `APP_URL`, `self.is_production`, `assertMobileOAuthRedirectAllowlist` & sót consumer `queue-worker` — CRITICAL
- **Reviewers**: Assumption Destroyer, Contract Verifier, Security Adversary, Failure Mode Analyst.
- **Bằng chứng**: `render-env.mjs:210-243, 521, 654-663`, `docker-compose.prod.yml:59-88, 127-171`, `config.py:39-51, 201-255`, `render-env.test.mjs:33-75, 288-297`, `test_auth_bff_token_exchange.py:83-100, 432-456`, `assetlinks.json/route.test.ts:27`, `validate_docker_ready.ps1:99,106`, `docker-compose.dev.yml:285-311`, `sync-env.*`, `check-env.*`.
- **Disposition**: **Accept** — Thêm `"APP_URL"` vào `TARGETS["compose-prod"]` và truyền đều cho 4 dịch vụ backend, kiểm tra qua `runtime_env in PROTECTED_RUNTIME_ENVS`, khóa `assertMobileOAuthRedirectAllowlist` theo `mobile`, và cập nhật đủ toàn bộ 6 nhóm tệp consumer/test trong Phase 2.

### Finding 4 (`[RT#4]`): `ws_smoke_ticket` không được dùng `ai-bot` + sửa `ws-corebe-smoke.py` & `WS_SMOKE_SECRET` — CRITICAL
- **Reviewers**: Security Adversary, Failure Mode Analyst, Assumption Destroyer.
- **Bằng chứng**: `services/ai_bot.py:32-89`, `ws_smoke_ticket.py:16-25`, `config.py:179`, `ws/auth_first_frame.py:45`, `main.py:299-368`, `chat_ws.py:74-99`, `ws-corebe-smoke.py:44-72`, `render-env.mjs:18-62, 214-243`.
- **Disposition**: **Accept** — Tuyệt đối không dùng AI bot làm subject smoke; tạo tài khoản smoke tổng hợp cô lập 0 hội thoại qua `WS_SMOKE_USER_ID`, yêu cầu secret >= 32 ký tự và nối `WS_SMOKE_SECRET` vào `render-env.mjs`, sửa `ws-corebe-smoke.py` gửi `client:hello` trên `/ws` và kỳ vọng `4003 CHAT_FORBIDDEN` trên `/v1/chat/ws/{uuid4}` (Phase 2).

### Finding 5 (`[RT#5]`): `restore_ticket` (`"typ"` vs `"type"`, sau MFA, revoke `jti`, `purge_at`), `reset_password`, `rotate_refresh_token` 2 nhánh & OTP Redis reset — CRITICAL
- **Reviewers**: Security Adversary, Failure Mode Analyst, Assumption Destroyer, Contract Verifier.
- **Bằng chứng**: `security.py:61,72,118-130,251-297`, `auth.py:381-412, 706-733, 1138-1142, 1299-1399, 1510-1536, 1648-1667`, `users.py:431-457, 513-548`, `refresh_tokens.py:18-31, 172-209, 225-260`, `oauth/*/callback/route.ts`.
- **Disposition**: **Accept** — Dùng `"typ": "restore_ticket"`, phát sau MFA khi `mfa_enabled=True`, kiểm tra `purge_at > now` + blacklist `jti` khi khôi phục, commit mật khẩu trước khi báo `403` (hoặc từ chối trước `GETDEL`), chặn cả 2 nhánh `rotate_refresh_token` bằng `RefreshTokenError`, xóa `auth:otp:attempts` trong `request_otp` + áp dụng cho `soft_delete_account`, và ghi rõ phần nối UI client BFF/Android là hạng mục nối tiếp (Phase 3 & `plan.md`).

### Finding 6 (`[RT#6]`): `health_sync.py` ánh xạ `MetricTypeEnum -> _HC_RECORD_TYPES` & savepoint cho `_apply_deletions` — CRITICAL
- **Reviewers**: Failure Mode Analyst, Contract Verifier, Assumption Destroyer, Security Adversary.
- **Bằng chứng**: `health_sync.py:66-86, 178-214, 345-377`, `schemas/devices.py:15-23`, `schemas/sync.py:124-168`.
- **Disposition**: **Accept** — Bổ sung bảng ánh xạ `METRIC_TYPE_TO_HC_RECORD_TYPE`, gom mọi `record_type` của tất cả bản ghi trong chunk lỗi, và bọc `_apply_deletions` trong `begin_nested()` (nếu lỗi thì giữ nguyên toàn bộ `next_changes_tokens`) (Phase 3).

### Finding 7 (`[RT#7]`): `SmsSender` tương thích `minSdk=29` & failover bất đồng bộ qua `SosEventReceiver` — CRITICAL
- **Reviewers**: Assumption Destroyer, Failure Mode Analyst.
- **Bằng chứng**: `app/build.gradle.kts:45`, `AndroidManifest.xml:1-40`, `SmsSender.kt:88-124`, `SosDispatcher.kt:151-162`, `SosEventReceiver.kt:28-31`.
- **Disposition**: **Accept** — Guard `activeModemCount` ở API 30+ (`Build.VERSION.SDK_INT >= R`), dùng API 34+ `SubscriptionManager.getSubscriptionId(slot)` cho đường không cần quyền (`runCatching` cho API 29–33), giữ `onParts` idempotent trước `sendMultipartTextMessage`, và nối cơ chế thử lại 1 lần trên SIM thay thế bất đồng bộ từ `SosEventReceiver` / `SosController` khi nhận mã lỗi radio/eSIM (Phase 4).

### Finding 8 (`[RT#8]`): Hiệu chỉnh toán học BT.601 PPG, hysteresis vs `maxFrameGapMs`, reset `measurementStartMs` & `Camera2CameraControl` — CRITICAL
- **Reviewers**: Failure Mode Analyst, Contract Verifier, Assumption Destroyer.
- **Bằng chứng**: `PpgSignalProcessor.kt:24-39, 61, 77-79, 93-124, 272-283`, `PpgSignalProcessorTest.kt:90-96, 145-183`, `PpgViewModel.kt:41, 71-125`, `PpgScreen.kt:460-502`.
- **Disposition**: **Accept** — Siết chặt Mode 1/Mode 2 chống false positive bàn ấm & trắng chói, chỉ bật hysteresis khi `samples.isNotEmpty()` với ngưỡng `<= 350 ms` & `<= 9` khung + tăng `maxFrameGapMs = 750L` + lưu `lastValidSnapshot`, xóa `measurementStartMs` khi về `NO_FINGER`, cập nhật đủ 3 test case trong `PpgSignalProcessorTest.kt`, và gộp khóa AF/macro vào `Camera2CameraControl.setCaptureRequestOptions` (Phase 5).

### Finding 9 (`[RT#9]`): Chuyển tiếp `visitorIpHeaders` trên HIBP BFF & siết `NfcPayloadPolicy` — HIGH
- **Reviewers**: Security Adversary.
- **Bằng chứng**: `server/frontend/src/app/api/v1/auth/check-password-breach/range/[prefix]/route.ts:39-53`, `rate_limit.py:55-87, 289-334`, `NfcTagWriter.kt:64-97, 129`, `services/emergency_sos.py:239`.
- **Disposition**: **Accept** — Chuyển tiếp `visitorIpHeaders(req.headers)` và trả đúng `429` trên BFF HIBP route, tạo `rate_limit_pwned_check` trong `rate_limit.py`, và bổ sung chặn `rawUserInfo`, single-label, IPv6 ULA/link-local/mapped, CGNAT và kiểm tra tiền tố `/e/` trong `NfcPayloadPolicy.validateShareUrl` (Phase 2).

### Finding 10 (`[RT#10]`): Chữ ký `_reject(close_code=...)`, `remove_group_member` giữ `ConversationDTO`, `react_to_message` savepoint nội bộ & `ai-worker` IP-pinning — HIGH
- **Reviewers**: Contract Verifier, Failure Mode Analyst, Security Adversary, Assumption Destroyer.
- **Bằng chứng**: `auth_first_frame.py:106-118, 137-155`, `test_authz_cross_user_ws.py`, `test_presence_broadcast.py`, `chat.py:926-1022, 1407-1446`, `test_conversations_group.py:201-651`, `schemas/chat.py:312-313`, `image_loader.py:29-38, 78-148`, `test_image_loader_security.py`.
- **Disposition**: **Accept** — Thêm `close_code: int = AUTH_REJECTED_CLOSE_CODE` + yêu cầu `jti` không rỗng + mock Redis ở 2 file WS test khác; giữ `remove_group_member` trả `ConversationDTO` nạp lại theo khóa chính (không lọc `deleted_at`) để khớp `ConversationResponse` và 6 caller test; đặt `begin_nested()` trong `services/chat.py:react_to_message`/`pin_message`; ghim IP ở tầng transport `httpcore`, mở bọc `ip.ipv4_mapped`, dùng `${AI_ALLOWED_IMAGE_HOSTS:-minio:9000}` và viết test trong `test_image_loader_security.py` (Phase 3).

### Finding 11 (`[RT#11]`): Layout & quyền riêng tư `ActiveSosDispatchBanner`, `EmergencyCardActivity.openIntent` 4 caller & `SosController.onSessionEnded()` — HIGH
- **Reviewers**: Security Adversary, Failure Mode Analyst, Assumption Destroyer, Contract Verifier.
- **Bằng chứng**: `GlassRoot.kt:59-110`, `MainActivity.kt:238-308`, `SosCountdownActivity.kt:71-72, 189, 259-338`, `HomeScreen.kt:270`, `SafetyScreen.kt:470`, `EmergencyCardTileService.kt:69`, `SosWidget.kt:117`, `SafetyCleanupModule.kt:12-20`, `SosController.kt:41, 429`.
- **Disposition**: **Accept** — Giữ banner trong `Column` khi `LockGate.Open`, hiển thị banner chỉ đọc không lộ PHI (không mở shortcut Thẻ khẩn cấp vượt quyền) khi `LockGate.Locked`, tạo `EmergencyCardActivity.openIntent(context)` có `FLAG_ACTIVITY_NEW_TASK` cho toàn bộ 4 caller, nút thu nhỏ mở `MainActivity` + `finish()`, và đặt `onSessionEnded()` trên `SosController` chỉ bỏ qua dừng khi `event.value?.isActive == true` (Phase 4 & `plan.md`).

### Finding 12 (`[RT#12]`): NFC `writingGuard` chỉ reset khi thất bại & `TagLostException` không bị `formatBlankTag` nuốt — HIGH
- **Reviewers**: Assumption Destroyer, Failure Mode Analyst.
- **Bằng chứng**: `SafetyScreen.kt:677-705`, `NfcTagWriter.kt:200-217, 252-265`.
- **Disposition**: **Accept** — Theo dõi `var succeeded = false` và chỉ `writingGuard.set(false)` trong `finally` nếu `!succeeded`; trong `formatBlankTag` ném lại `TagLostException` trước khi ánh xạ `IOException`/`FormatException` sang `UnsupportedTag` (Phase 4).

### Finding 13 (`[RT#13]`): `MedLabelScanSheet.kt` dùng `rememberBottomSheetState` đúng BOM & `rememberUpdatedState(busy)` — HIGH
- **Reviewers**: Assumption Destroyer, Failure Mode Analyst, Security Adversary, Contract Verifier.
- **Bằng chứng**: `MedLabelScanSheet.kt:35-37, 85-102, 121-126`, `gradle/libs.versions.toml:10`.
- **Disposition**: **Accept** — Khai báo `busy` và `latestBusy by rememberUpdatedState(busy)` trước `rememberBottomSheetState`, giữ đúng API BOM `2026.11.01` với `enabledValues`/`confirmValueChange` đọc `latestBusy` + `sheetGesturesEnabled = !busy` + `shouldDismissOnBackPress = !busy` (Phase 6).

### Finding 14 (`[RT#14]`): `ShareTargetActivity` không strip trên `CancellationException`, `HomeRepository` dùng `summaryJson = null`, & `test_mobile_route_mapping.py` dùng `parents[4]` + OkHttp SSE — HIGH
- **Reviewers**: Failure Mode Analyst, Contract Verifier, Assumption Destroyer, Security Adversary.
- **Bằng chứng**: `ShareTargetActivity.kt:21-68`, `IncomingSharedImage.kt:248, 270-287`, `DashboardApi.kt:42-51`, `HomeRepository.kt:55-62, 107-133`, `VitalScore.kt:111-131`, `test_mobile_route_mapping.py:21-24`, `ChatRepository.kt:75`.
- **Disposition**: **Accept** — Giữ `stripShareExtras` trong `IncomingSharedImage.ingestFromIntent` chỉ khi kết thúc bình thường (không chạy trên `CancellationException`); đặt `summaryJson = null` (không phải `"{}"`) khi sang ngày mới mà `summaryRes` lỗi; tính `_ANDROID_ROOT = Path(__file__).resolve().parents[4] / "app" / ...` và kiểm tra thêm OkHttp `v1/...` như `ChatRepository.kt:75` (Phase 7).

### Finding 15 (`[RT#15]`): `BreathingHaptics` dùng `VibrationAttributes.USAGE_MEDIA` (thay vì `USAGE_HARDWARE_FEEDBACK`) — MEDIUM
- **Reviewers**: Assumption Destroyer.
- **Bằng chứng**: `BreathingHaptics.kt:39-62`, `SosController.kt:471`.
- **Disposition**: **Accept** — Đổi sang `VibrationAttributes.USAGE_MEDIA` (hoặc `USAGE_ACCESSIBILITY`) trên API 33+ để nhịp thở không bị tắt chung theo tùy chọn rung phím chạm (Phase 7).
